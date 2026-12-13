package com.chosenplayer.tv.epg

import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.sources.SharedHttp
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
            val enabled = sources
                .filter { it.Enabled && it.Url.startsWith("http") }
                .sortedBy { it.Priority }
                .take(12)
            var done = 0
            for (src in enabled) {
                done++
                onStatus("EPG ($done/${enabled.size}): ${src.Name}")
                runCatching {
                    val data = downloadAndParse(src, force)
                    if (data.isNotEmpty()) {
                        loadedSources[src.Url] = data
                        rebuildIndex()
                    }
                }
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
                    .header("User-Agent", "ChosenPlayer/1.0 (AndroidTV)")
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


    // Fast two-phase EPG schedule search across ALL loaded XMLTV feeds + Provider EPG!
    // Finds channels that are airing NOW, will air SOON, or recently AIRED a program matching all tokens (e.g. "Boston").
    fun findMatchingProgramsForChannels(
        serverId: String,
        serverOffsetMinutes: Int,
        channels: List<ChannelItem>,
        tokens: List<String>
    ): Map<String, EpgProgram> {
        if (tokens.isEmpty() || channels.isEmpty()) return emptyMap()
        val now = System.currentTimeMillis()
        val shiftMs = serverOffsetMinutes * 60_000L

        fun pickBestMatchingProgram(progs: List<EpgProgram>, extraOffsetMin: Int = 0): EpgProgram? {
            val checkNow = now - shiftMs - extraOffsetMin * 60_000L
            var liveHit: EpgProgram? = null
            var upcomingHit: EpgProgram? = null
            var recentPastHit: EpgProgram? = null

            for (p in progs) {
                val hay = "${p.title} ${p.description} ${p.category}".lowercase(Locale.ROOT)
                if (!tokens.all { hay.contains(it) }) continue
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

        // Phase 1: Scan loaded XMLTV channels ONCE to find only the XMLTV channels whose schedule matches tokens
        val matchingXmltvById = HashMap<String, EpgProgram>()
        val matchingXmltvByNorm = HashMap<String, EpgProgram>()
        val matchingXmltvByAlias = HashMap<String, EpgProgram>()
        val matchingXmltvEntries = ArrayList<Pair<IndexedEntry, EpgProgram>>()

        for (srcMap in loadedSources.values) {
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
                if (primaryNorm.length >= 3 && matchingXmltvEntries.size < 120) {
                    matchingXmltvEntries.add(
                        IndexedEntry(
                            entry = entry,
                            normalizedName = primaryNorm,
                            country = country,
                            numbersKey = ChannelNormalizer.extractNumbersKey(primaryNorm)
                        ) to hit
                    )
                }
            }
        }

        val provMap = providerEpg[serverId]
        val hits = LinkedHashMap<String, EpgProgram>()

        // Phase 2: Match active server channels against provider EPG + matching XMLTV indexes in O(N)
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

            // 2b. Provider EPG (Stalker bulk/short EPG or Xtream short EPG)
            val provProgs = provMap?.get(ch.id)
            if (!provProgs.isNullOrEmpty()) {
                val m = pickBestMatchingProgram(provProgs)
                if (m != null) {
                    hits[ch.uniqueKey] = m
                    continue
                }
            }

            if (matchingXmltvById.isEmpty()) continue

            // 2c. Cached EPG resolution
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

            // 2e. Normalized name & canonical alias lookup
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

            // 2f. Fast fuzzy match ONLY against the small set of matching XMLTV channels
            if (normName.length >= 4 && matchingXmltvEntries.isNotEmpty()) {
                val qNums = ChannelNormalizer.extractNumbersKey(normName)
                for ((idxEntry, prog) in matchingXmltvEntries) {
                    if (idxEntry.numbersKey != qNums) continue
                    val score = ChannelNormalizer.computeSimilarity(normName, idxEntry.normalizedName, ch.countryHint, idxEntry.country)
                    if (score >= 0.82) {
                        hits[ch.uniqueKey] = prog
                        break
                    }
                }
            }
        }
        return hits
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
