package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.SharedHttp
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class EpgEngine(private val storage: AppStorage) {
    private data class IndexedEntry(
        val entry: XmltvChannelEntry,
        val normalizedName: String,
        val country: String,
        val numbersKey: String
    )

    private val syncMutex = Mutex()
    private val epgCacheDir = File(storage.cacheDir, "epg").apply { mkdirs() }

    val sources: MutableList<EpgSourceConfig> = storage.loadBundledEpgSources().toMutableList()
    private val overrides = ConcurrentHashMap<String, EpgOverride>().apply {
        putAll(storage.loadEpgOverrides())
    }
    private val providerEpg = ConcurrentHashMap<String, ConcurrentHashMap<String, List<EpgProgram>>>()
    private val loadedSources = ConcurrentHashMap<String, Map<String, XmltvChannelEntry>>()
    private val matchCache = ConcurrentHashMap<String, EpgResolution>()

    @Volatile private var byExactId: Map<String, XmltvChannelEntry> = emptyMap()
    @Volatile private var byNormalized: Map<String, List<XmltvChannelEntry>> = emptyMap()
    @Volatile private var byAlias: Map<String, List<XmltvChannelEntry>> = emptyMap()
    @Volatile private var byToken: Map<String, List<IndexedEntry>> = emptyMap()
    @Volatile var totalIndexedChannels: Int = 0
        private set
    @Volatile var loadedSourceCount: Int = 0
        private set

    fun setProviderPrograms(serverId: String, channelId: String, programs: List<EpgProgram>) {
        if (programs.isEmpty()) return
        val map = providerEpg.getOrPut(serverId) { ConcurrentHashMap() }
        map[channelId] = programs
        matchCache.remove("$serverId|$channelId")
    }

    fun setBulkProviderPrograms(serverId: String, bulk: Map<String, List<EpgProgram>>) {
        if (bulk.isEmpty()) return
        val map = providerEpg.getOrPut(serverId) { ConcurrentHashMap() }
        for ((chId, progs) in bulk) {
            if (progs.isNotEmpty()) {
                map[chId] = progs
                matchCache.remove("$serverId|$chId")
            }
        }
    }

    suspend fun syncEnabledSources(force: Boolean = false, onStatus: (String) -> Unit = {}) {
        syncMutex.withLock {
            // Prioritize fast gzipped epgshare01 / iptv-epg feeds (Sports, US, UK, IL) BEFORE slower feeds
            val enabled = sources
                .filter { it.Enabled && it.Url.startsWith("http") }
                .sortedWith(
                    compareBy<EpgSourceConfig> { if (it.Url.contains("epgshare01", true)) 0 else if (it.Url.endsWith(".gz", true)) 1 else 2 }
                        .thenBy { it.Priority }
                )
                .take(10)

            val doneCount = AtomicInteger(0)
            val total = enabled.size
            val gate = Semaphore(4)

            coroutineScope {
                enabled.map { src ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val data = withTimeoutOrNull(20_000L) {
                                runCatching { downloadAndParse(src, force) }.getOrNull()
                            }
                            if (!data.isNullOrEmpty()) {
                                loadedSources[src.Url] = data
                                synchronized(this@EpgEngine) {
                                    rebuildIndex()
                                }
                            }
                            val done = doneCount.incrementAndGet()
                            loadedSourceCount = loadedSources.size
                            onStatus("EPG ($done/$total): $totalIndexedChannels ch")
                        }
                    }
                }.awaitAll()
            }

            loadedSourceCount = loadedSources.size
            onStatus("EPG: $totalIndexedChannels ch ($loadedSourceCount src)")
        }
    }

    private suspend fun downloadAndParse(cfg: EpgSourceConfig, force: Boolean): Map<String, XmltvChannelEntry> =
        withContext(Dispatchers.IO) {
            val hash = md5(cfg.Url)
            val cacheFile = File(epgCacheDir, "$hash.xml.bin")
            val fresh = cacheFile.exists() && !force && (System.currentTimeMillis() - cacheFile.lastModified()) < 6L * 3600_000L
            if (!fresh) {
                val req = Request.Builder()
                    .url(cfg.Url)
                    .header("User-Agent", "ChosenPlayer/1.8 (AndroidTV)")
                    .build()
                SharedHttp.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyMap()
                    val body = resp.body ?: return@withContext emptyMap()
                    cacheFile.outputStream().use { out -> body.byteStream().copyTo(out) }
                }
            }
            cacheFile.inputStream().use { inp ->
                XmltvParser.parseStream(inp, cfg.Name, cfg.CountryCode, cfg.Priority)
            }
        }

    private fun rebuildIndex() {
        val newExact = HashMap<String, XmltvChannelEntry>(4096)
        val newNorm = HashMap<String, MutableList<XmltvChannelEntry>>(4096)
        val newAlias = HashMap<String, MutableList<XmltvChannelEntry>>(512)
        val newToken = HashMap<String, MutableList<IndexedEntry>>(4096)

        val entries = loadedSources.values.flatMap { it.values }
            .filter { it.programs.isNotEmpty() }
            .sortedBy { it.priority }

        for (entry in entries) {
            val lowId = entry.channelId.lowercase(Locale.ROOT)
            newExact.putIfAbsent(lowId, entry)
            val cleanId = lowId.substringBefore('.')
            if (cleanId.isNotEmpty()) newExact.putIfAbsent(cleanId, entry)

            val names = if (entry.displayNames.isNotEmpty()) entry.displayNames else listOf(entry.channelId)
            val country = if (entry.countryCode.isNotEmpty() && !entry.countryCode.equals("ALL", ignoreCase = true)) {
                entry.countryCode.uppercase(Locale.ROOT)
            } else {
                ChannelNormalizer.detectCountry(names.first(), "", entry.channelId)
            }

            var primaryNorm = ""
            for (dn in names) {
                val norm = ChannelNormalizer.normalize(dn)
                if (norm.isEmpty()) continue
                if (primaryNorm.isEmpty()) primaryNorm = norm
                newNorm.getOrPut(norm) { ArrayList() }.add(entry)
                val alias = ChannelNormalizer.getCanonicalAlias(norm, country)
                if (alias.isNotEmpty()) newAlias.getOrPut(alias) { ArrayList() }.add(entry)
            }

            if (primaryNorm.length >= 3) {
                val item = IndexedEntry(
                    entry = entry,
                    normalizedName = primaryNorm,
                    country = country,
                    numbersKey = ChannelNormalizer.extractNumbersKey(primaryNorm)
                )
                for (tok in primaryNorm.split(' ').distinct()) {
                    if (tok.isNotEmpty()) newToken.getOrPut(tok) { ArrayList() }.add(item)
                }
            }
        }

        byExactId = newExact
        byNormalized = newNorm
        byAlias = newAlias
        byToken = newToken
        totalIndexedChannels = entries.size
        matchCache.clear()
    }

    fun resolve(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        matchCache[channel.uniqueKey]?.let { return it }
        val res = resolveInternal(serverOffsetMinutes, channel)
        matchCache[channel.uniqueKey] = res
        return res
    }

    private fun resolveInternal(serverOffsetMinutes: Int, channel: ChannelItem): EpgResolution {
        val now = System.currentTimeMillis()

        overrides[channel.uniqueKey]?.let { ov ->
            if (ov.xmltvChannelId.isNotEmpty()) {
                val entry = byExactId[ov.xmltvChannelId.lowercase(Locale.ROOT)]
                if (entry != null && entry.programs.isNotEmpty()) {
                    return EpgResolution(entry.programs, "Manual · ${entry.sourceName}", "Manual", entry.channelId, entry.displayNames.firstOrNull() ?: entry.channelId, ov.offsetMinutes)
                }
            }
        }

        val provProgs = providerEpg[channel.serverId]?.get(channel.id)
        if (!provProgs.isNullOrEmpty()) {
            val check = now - serverOffsetMinutes * 60_000L
            if (provProgs.any { it.isLiveAt(check) }) {
                return EpgResolution(provProgs, "Provider", "Provider")
            }
        }

        var matched: XmltvChannelEntry? = null
        var matchType = "None"

        if (channel.tvgId.isNotBlank()) {
            val low = channel.tvgId.trim().lowercase(Locale.ROOT)
            matched = byExactId[low] ?: byExactId[low.substringBefore('.')]
            if (matched != null) matchType = "ExactId"
        }

        val normName = ChannelNormalizer.normalize(channel.name)
        val country = channel.countryHint

        if (matched == null && normName.isNotEmpty()) {
            val alias = ChannelNormalizer.getCanonicalAlias(normName, country)
            if (alias.isNotEmpty()) {
                matched = pickBest(byAlias[alias], country)
                if (matched != null) matchType = "Alias"
            }
        }

        if (matched == null && normName.isNotEmpty()) {
            matched = pickBest(byNormalized[normName], country)
            if (matched != null) matchType = "ExactName"
        }

        if (matched == null && normName.length >= 3 && byToken.isNotEmpty()) {
            val qNums = ChannelNormalizer.extractNumbersKey(normName)
            val seen = HashSet<IndexedEntry>()
            var bestScore = 0.78
            var best: IndexedEntry? = null
            for (tok in normName.split(' ')) {
                val bucket = byToken[tok] ?: continue
                for (item in bucket) {
                    if (!seen.add(item)) continue
                    if (item.numbersKey != qNums) continue
                    val score = ChannelNormalizer.computeSimilarity(normName, item.normalizedName, country, item.country)
                    if (score > bestScore) {
                        bestScore = score
                        best = item
                        if (score >= 0.99) break
                    }
                }
                if (bestScore >= 0.99) break
            }
            if (best != null) {
                matched = best.entry
                matchType = "Fuzzy"
            }
        }

        if (matched != null && matched.programs.isNotEmpty()) {
            return EpgResolution(
                programs = matched.programs,
                sourceLabel = matched.sourceName,
                matchType = matchType,
                matchedXmltvId = matched.channelId,
                matchedXmltvName = matched.displayNames.firstOrNull() ?: matched.channelId
            )
        }

        if (!provProgs.isNullOrEmpty()) {
            return EpgResolution(provProgs, "Provider", "Provider")
        }
        return EpgResolution.EMPTY
    }

    // Ultra-fast O(N) EPG schedule search (< 25ms even on 20,000 channels — zero expensive Levenshtein scan!)
    fun findMatchingProgramsForChannels(
        serverId: String,
        serverOffsetMinutes: Int,
        channels: List<ChannelItem>,
        tokens: List<String>
    ): Map<String, EpgProgram> {
        if (tokens.isEmpty() || channels.isEmpty()) return emptyMap()
        val now = System.currentTimeMillis()
        val shiftMs = serverOffsetMinutes * 60_000L

        fun pickBestMatchingProgram(progs: List<EpgProgram>): EpgProgram? {
            val checkNow = now - shiftMs
            var liveHit: EpgProgram? = null
            var upcomingHit: EpgProgram? = null
            var recentPastHit: EpgProgram? = null

            for (p in progs) {
                val tLow = p.title.lowercase(Locale.ROOT)
                val matchesTitle = tokens.all { tLow.contains(it) }
                val matchesFull = matchesTitle || run {
                    val dLow = p.description.lowercase(Locale.ROOT)
                    tokens.all { tLow.contains(it) || dLow.contains(it) }
                }
                if (!matchesFull) continue

                when {
                    p.isLiveAt(checkNow) -> {
                        liveHit = p
                        break
                    }
                    p.startUtcMs > checkNow -> {
                        if (upcomingHit == null || p.startUtcMs < upcomingHit.startUtcMs) {
                            upcomingHit = p
                        }
                    }
                    else -> {
                        if (recentPastHit == null || p.endUtcMs > recentPastHit.endUtcMs) {
                            recentPastHit = p
                        }
                    }
                }
            }
            return liveHit ?: upcomingHit ?: recentPastHit
        }

        // Phase 1: Scan loaded XMLTV channels ONCE and build tiny O(1) lookup maps ONLY for matching entries
        val matchingXmltvById = HashMap<String, EpgProgram>(256)
        val matchingXmltvByNorm = HashMap<String, EpgProgram>(256)
        val matchingXmltvByAlias = HashMap<String, EpgProgram>(64)
        val matchingXmltvByToken = HashMap<String, MutableList<Pair<IndexedEntry, EpgProgram>>>(256)

        val sourcesSnapshot = loadedSources.values.toList()
        for (srcMap in sourcesSnapshot) {
            for (entry in srcMap.values) {
                val hit = pickBestMatchingProgram(entry.programs) ?: continue
                val lowId = entry.channelId.lowercase(Locale.ROOT)
                matchingXmltvById.putIfAbsent(lowId, hit)
                val cleanId = lowId.substringBefore('.')
                if (cleanId.isNotEmpty()) matchingXmltvById.putIfAbsent(cleanId, hit)

                val names = if (entry.displayNames.isNotEmpty()) entry.displayNames else listOf(entry.channelId)
                val country = if (entry.countryCode.isNotEmpty() && !entry.countryCode.equals("ALL", ignoreCase = true)) {
                    entry.countryCode.uppercase(Locale.ROOT)
                } else {
                    ChannelNormalizer.detectCountry(names.first(), "", entry.channelId)
                }
                var primaryNorm = ""
                for (dn in names) {
                    val norm = ChannelNormalizer.normalize(dn)
                    if (norm.isEmpty()) continue
                    if (primaryNorm.isEmpty()) primaryNorm = norm
                    matchingXmltvByNorm.putIfAbsent(norm, hit)
                    val alias = ChannelNormalizer.getCanonicalAlias(norm, country)
                    if (alias.isNotEmpty()) matchingXmltvByAlias.putIfAbsent(alias, hit)
                }
                if (primaryNorm.length >= 3) {
                    val idxEntry = IndexedEntry(
                        entry = entry,
                        normalizedName = primaryNorm,
                        country = country,
                        numbersKey = ChannelNormalizer.extractNumbersKey(primaryNorm)
                    )
                    for (tok in primaryNorm.split(' ').distinct()) {
                        if (tok.length >= 3) {
                            val bucket = matchingXmltvByToken.getOrPut(tok) { ArrayList() }
                            if (bucket.size < 25) bucket.add(idxEntry to hit)
                        }
                    }
                }
            }
        }

        val provMap = providerEpg[serverId]
        val hits = LinkedHashMap<String, EpgProgram>()
        val hasXmltvMatches = matchingXmltvById.isNotEmpty()

        // Phase 2: Pure O(1) hash lookups + capped token-bucket check per channel
        for (ch in channels) {
            // 2a. Manual override
            val ov = overrides[ch.uniqueKey]
            if (ov != null && ov.xmltvChannelId.isNotEmpty()) {
                val m = matchingXmltvById[ov.xmltvChannelId.lowercase(Locale.ROOT)]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            // 2b. Provider EPG
            val provProgs = provMap?.get(ch.id)
            if (!provProgs.isNullOrEmpty()) {
                val m = pickBestMatchingProgram(provProgs)
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            if (!hasXmltvMatches) continue

            // 2c. Already cached EPG resolution
            val cached = matchCache[ch.uniqueKey]
            if (cached != null && cached.matchedXmltvId.isNotEmpty()) {
                val m = matchingXmltvById[cached.matchedXmltvId.lowercase(Locale.ROOT)]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            // 2d. Direct tvgId lookup
            if (ch.tvgId.isNotBlank()) {
                val low = ch.tvgId.trim().lowercase(Locale.ROOT)
                val m = matchingXmltvById[low] ?: matchingXmltvById[low.substringBefore('.')]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            // 2e. Normalized name & alias O(1) lookup
            val normName = ChannelNormalizer.normalize(ch.name)
            if (normName.isEmpty()) continue
            val alias = ChannelNormalizer.getCanonicalAlias(normName, ch.countryHint)
            if (alias.isNotEmpty()) {
                val m = matchingXmltvByAlias[alias]
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }
            val exactNorm = matchingXmltvByNorm[normName]
            if (exactNorm != null) {
                hits[ch.uniqueKey] = exactNorm
                continue
            }

            // 2f. Fast token-bucket prefix/containment match (zero Levenshtein overhead!)
            if (normName.length >= 4 && matchingXmltvByToken.isNotEmpty()) {
                val chTokens = normName.split(' ').filter { it.length >= 3 }
                if (chTokens.isNotEmpty()) {
                    val qNums = ChannelNormalizer.extractNumbersKey(normName)
                    var checked = 0
                    var found: EpgProgram? = null
                    for (t in chTokens) {
                        val bucket = matchingXmltvByToken[t] ?: continue
                        for ((idxEntry, prog) in bucket) {
                            if (idxEntry.numbersKey != qNums) continue
                            checked++
                            if (idxEntry.normalizedName.contains(normName) || normName.contains(idxEntry.normalizedName)) {
                                found = prog
                                break
                            }
                            if (checked >= 8) break
                        }
                        if (found != null || checked >= 8) break
                    }
                    if (found != null) hits[ch.uniqueKey] = found
                }
            }
        }
        return hits
    }


    fun searchIndexedChannels(query: String, limit: Int = 40): List<Pair<String, String>> {
        val q = query.trim().lowercase(Locale.ROOT)
        val out = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        for (srcMap in loadedSources.values) {
            for (entry in srcMap.values) {
                val id = entry.channelId
                val name = entry.displayNames.firstOrNull() ?: id
                if (q.isEmpty() || name.lowercase(Locale.ROOT).contains(q) || id.lowercase(Locale.ROOT).contains(q)) {
                    if (seen.add(id)) {
                        out.add(id to "$name (${entry.sourceName})")
                        if (out.size >= limit) return out
                    }
                }
            }
        }
        return out
    }

    fun setManualOverride(channelKey: String, xmltvId: String, offsetMinutes: Int) {
        if (xmltvId.isBlank() && offsetMinutes == 0) {
            overrides.remove(channelKey)
        } else {
            overrides[channelKey] = EpgOverride(xmltvChannelId = xmltvId.trim(), offsetMinutes = offsetMinutes)
        }
        storage.saveEpgOverrides(overrides.toMap())
        matchCache.remove(channelKey)
    }

    fun addCustomXmltvUrl(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http", ignoreCase = true)) return
        if (sources.none { it.Url.equals(clean, ignoreCase = true) }) {
            sources.add(0, EpgSourceConfig(Name = "Custom XMLTV", Url = clean, CountryCode = "ALL", Priority = 1, Enabled = true))
        }
    }

    private fun pickBest(list: List<XmltvChannelEntry>?, country: String): XmltvChannelEntry? {
        if (list.isNullOrEmpty()) return null
        if (country.isNotEmpty()) {
            list.firstOrNull { it.countryCode.equals(country, ignoreCase = true) }?.let { return it }
        }
        return list.first()
    }

    private fun md5(s: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
