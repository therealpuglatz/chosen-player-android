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

    suspend fun syncEnabledSources(force: Boolean = false, onStatus: (String) -> Unit = {}) {
        syncMutex.withLock {
            val enabled = sources.filter { it.Enabled && it.Url.startsWith("http") }.take(8)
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
