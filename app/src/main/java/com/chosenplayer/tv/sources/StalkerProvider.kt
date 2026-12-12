package com.chosenplayer.tv.sources

import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class StalkerProvider(
    private val serverId: String,
    rawUrl: String,
    rawMac: String
) : SourceProvider {

    override val type: SourceType = SourceType.STALKER
    override var expiryText: String = ""
        private set
    override val providerEpgUrls: List<String> = emptyList()

    private var endpointUrl: String = normalizeEndpoint(rawUrl)
    private val mac: String = rawMac.trim().lowercase(Locale.ROOT)
    private var token: String = ""
    private var handshakeRandom: String = ""
    private var cookieHeader: String = ""

    private val genreMap = LinkedHashMap<String, String>()
    private val vodCatMap = LinkedHashMap<String, String>()
    private val seriesCatMap = LinkedHashMap<String, String>()
    @Volatile private var cachedLive: List<ChannelItem> = emptyList()
    private val knownVod = LinkedHashMap<String, VodItem>()
    private val knownSeries = LinkedHashMap<String, SeriesItem>()

    companion object {
        private const val MAG_UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

        fun normalizeEndpoint(input: String): String {
            val trimmed = input.trim()
            val uri = URI(trimmed)
            val origin = "${uri.scheme}://${uri.authority}"
            var path = (uri.path ?: "").trimEnd('/')
            if (path.endsWith("/c", ignoreCase = true)) {
                path = path.substring(0, path.length - 2)
            }
            if (!path.endsWith(".php", ignoreCase = true)) {
                path += "/portal.php"
            }
            return origin + path
        }

        fun probeRoutes(input: String): List<String> {
            val first = normalizeEndpoint(input)
            val uri = URI(first)
            val origin = "${uri.scheme}://${uri.authority}"
            var basePath = uri.path.substringBeforeLast('/', "")
            if (basePath.endsWith("/server", ignoreCase = true)) {
                basePath = basePath.substring(0, basePath.length - 7)
            }
            val list = LinkedHashSet<String>()
            list.add(first)
            for (root in listOf(basePath, "", "/stalker_portal", "/ministra")) {
                for (script in listOf("/portal.php", "/server/load.php")) {
                    list.add(origin + root + script)
                }
            }
            return list.toList()
        }

        private fun hexHash(algo: String, input: String): String {
            val bytes = MessageDigest.getInstance(algo).digest(input.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02X".format(it) }
        }
    }

    private fun buildHeaders(): Map<String, String> {
        val macEnc = URLEncoder.encode(mac, "UTF-8")
        val cookies = buildString {
            append("mac=$macEnc; stb_lang=en; timezone=UTC")
            if (cookieHeader.isNotEmpty()) {
                append("; ")
                append(cookieHeader)
            }
        }
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = MAG_UA
        map["X-User-Agent"] = "Model: MAG250; Link: WiFi"
        map["Cookie"] = cookies
        if (token.isNotEmpty()) map["Authorization"] = "Bearer $token"
        return map
    }

    private fun buildStreamHeaders(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = MAG_UA
        map["X-User-Agent"] = "Model: MAG250; Link: WiFi"
        return map
    }

    private suspend fun callJs(type: String, action: String, vararg params: Pair<String, String>): Any? =
        withContext(Dispatchers.IO) {
            val sb = StringBuilder(endpointUrl)
            sb.append(if (endpointUrl.contains('?')) '&' else '?')
            sb.append("type=").append(URLEncoder.encode(type, "UTF-8"))
            sb.append("&action=").append(URLEncoder.encode(action, "UTF-8"))
            sb.append("&JsHttpRequest=1-xml")
            for ((k, v) in params) {
                sb.append('&').append(URLEncoder.encode(k, "UTF-8"))
                    .append('=').append(URLEncoder.encode(v, "UTF-8"))
            }
            val reqBuilder = Request.Builder().url(sb.toString())
            for ((k, v) in buildHeaders()) reqBuilder.header(k, v)
            SharedHttp.client.newCall(reqBuilder.build()).execute().use { resp ->
                val setCookies = resp.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    val pairs = setCookies.mapNotNull { it.substringBefore(';').trim().takeIf { p -> p.contains('=') } }
                    if (pairs.isNotEmpty()) cookieHeader = pairs.joinToString("; ")
                }
                val body = resp.body?.string()?.trim() ?: ""
                if (body.isEmpty()) return@use null
                val jsonObj = runCatching { JSONObject(body) }.getOrNull() ?: return@use null
                jsonObj.opt("js")
            }
        }

    private fun extractArray(js: Any?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        when (js) {
            is JSONArray -> {
                for (i in 0 until js.length()) js.optJSONObject(i)?.let { out.add(it) }
            }
            is JSONObject -> {
                val data = js.optJSONArray("data")
                if (data != null) {
                    for (i in 0 until data.length()) data.optJSONObject(i)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private suspend fun fetchProfileFull(): JSONObject? {
        val macUpper = mac.uppercase(Locale.ROOT)
        val sn = hexHash("MD5", macUpper).take(13)
        val devId = hexHash("SHA-256", macUpper)
        val sig = hexHash("SHA-256", sn + macUpper + devId)
        val metricsJson = JSONObject().apply {
            put("mac", macUpper)
            put("sn", sn)
            put("model", "MAG250")
            put("type", "STB")
            put("uid", "")
            put("random", handshakeRandom)
        }.toString()

        val full = runCatching {
            callJs(
                "stb", "get_profile",
                "hd" to "1",
                "ver" to "ImageDescription: 0.2.18-r14-pub-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.1.0; API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566",
                "num_banks" to "2",
                "sn" to sn,
                "stb_type" to "MAG250",
                "image_version" to "218",
                "video_out" to "hdmi",
                "device_id" to devId,
                "device_id2" to devId,
                "signature" to sig,
                "auth_second_step" to "1",
                "hw_version" to "1.7-BD-00",
                "not_valid_token" to "0",
                "metrics" to metricsJson,
                "api_signature" to "263"
            ) as? JSONObject
        }.getOrNull()

        return full ?: runCatching {
            callJs("stb", "get_profile", "stb_type" to "MAG250", "hd" to "1") as? JSONObject
        }.getOrNull()
    }

    private suspend fun refreshSession() {
        runCatching {
            val hello = callJs("stb", "handshake", "token" to "") as? JSONObject
            val tok = hello?.optString("token", "")?.trim() ?: ""
            if (tok.isNotEmpty()) {
                token = tok
                handshakeRandom = hello?.optString("random", "") ?: ""
            }
            fetchProfileFull()
        }
    }

    override suspend fun connect(onProgress: (String) -> Unit) {
        onProgress("Stalker handshake...")
        var connected = false
        var lastErr = "Portal unreachable"
        for (route in probeRoutes(endpointUrl)) {
            endpointUrl = route
            try {
                val hello = callJs("stb", "handshake", "token" to "") as? JSONObject
                val tok = hello?.optString("token", "")?.trim() ?: ""
                if (tok.isNotEmpty()) {
                    token = tok
                    handshakeRandom = hello?.optString("random", "") ?: ""
                    connected = true
                    break
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Handshake error"
            }
        }
        if (!connected) throw IllegalStateException("Stalker handshake failed: $lastErr")

        onProgress("Loading MAG250 profile...")
        val profile = fetchProfileFull()
        // Initialize portal localization so Ministra doesn't return raw template keys like video_name_format
        runCatching { callJs("stb", "get_localization") }

        val accInfo = runCatching { callJs("account_info", "get_main_info") as? JSONObject }.getOrNull()
        val exp = accInfo?.optString("phone", "")?.ifBlank { null }
            ?: accInfo?.optString("end_date", "")?.ifBlank { null }
            ?: profile?.optString("expire_billing_date", "")?.ifBlank { null }
        if (!exp.isNullOrBlank()) expiryText = exp.take(16)

        onProgress("Loading live genres...")
        getCategories("live")

        onProgress("Loading live channels...")
        cachedLive = loadAllLiveChannels()
    }

    override suspend fun getCategories(mediaType: String): List<CategoryInfo> {
        val (type, action) = when (mediaType) {
            "vod" -> "vod" to "get_categories"
            "series" -> "series" to "get_categories"
            else -> "itv" to "get_genres"
        }
        val rows = extractArray(callJs(type, action))
        val list = ArrayList<CategoryInfo>()
        val map = LinkedHashMap<String, String>()
        for (r in rows) {
            val id = r.optString("id", "").trim()
            val title = r.optString("title", r.optString("name", "")).trim()
            if (id.isNotEmpty() && id != "*") {
                list.add(CategoryInfo(id = id, name = title.ifEmpty { "Category $id" }, mediaType = mediaType))
                map[id] = title
            }
        }
        when (mediaType) {
            "vod" -> { vodCatMap.clear(); vodCatMap.putAll(map) }
            "series" -> { seriesCatMap.clear(); seriesCatMap.putAll(map) }
            else -> { genreMap.clear(); genreMap.putAll(map) }
        }
        return list
    }

    private suspend fun loadAllLiveChannels(): List<ChannelItem> {
        val bulkRows = runCatching { extractArray(callJs("itv", "get_all_channels")) }.getOrDefault(emptyList())
        if (bulkRows.isNotEmpty()) {
            return bulkRows.mapNotNull { mapChannel(it, "") }
        }
        val list = ArrayList<ChannelItem>()
        val seen = HashSet<String>()
        for (page in 1..25) {
            val js = runCatching {
                callJs("itv", "get_ordered_list", "genre" to "*", "p" to page.toString(), "sortby" to "number")
            }.getOrNull()
            val rows = extractArray(js)
            if (rows.isEmpty()) break
            val before = seen.size
            for (r in rows) {
                val ch = mapChannel(r, "")
                if (ch != null && seen.add(ch.id)) list.add(ch)
            }
            if (seen.size == before) break
        }
        return list
    }

    private fun mapChannel(r: JSONObject, fallbackCatId: String): ChannelItem? {
        val cmd = r.optString("cmd", "").trim()
        val id = r.optString("id", "").trim()
        if (id.isEmpty() || cmd.isEmpty()) return null
        val name = r.optString("name", r.optString("title", "Channel $id")).trim()
        val catId = r.optString("tv_genre_id", r.optString("genre_id", fallbackCatId)).trim()
        val catName = genreMap[catId] ?: r.optString("genre_name", "")
        val hasArchive = r.optString("tv_archive", "0") == "1" || r.optInt("tv_archive_duration", 0) > 0
        val archDur = r.optInt("tv_archive_duration", 0)
        return ChannelItem(
            serverId = serverId,
            id = id,
            name = name,
            categoryId = catId,
            categoryName = catName,
            logoUrl = resolveAbsoluteUrl(r.optString("logo", "")),
            cmd = cmd,
            tvgName = name,
            countryHint = ChannelNormalizer.detectCountry(name, catName, ""),
            isSports = ChannelNormalizer.isSportsChannel(name, catName),
            hasArchive = hasArchive,
            archiveHours = if (hasArchive) (if (archDur > 0) archDur else 72) else 0
        )
    }

    override suspend fun getLiveChannels(categoryId: String): List<ChannelItem> {
        if (cachedLive.isEmpty()) cachedLive = loadAllLiveChannels()
        if (categoryId.isBlank() || categoryId == "*") return cachedLive
        val filtered = cachedLive.filter { it.categoryId == categoryId }
        if (filtered.isNotEmpty()) return filtered
        val extra = ArrayList<ChannelItem>()
        for (page in 1..10) {
            val rows = extractArray(callJs("itv", "get_ordered_list", "genre" to categoryId, "p" to page.toString(), "sortby" to "number"))
            if (rows.isEmpty()) break
            for (r in rows) mapChannel(r, categoryId)?.let { extra.add(it) }
            if (rows.size < 14) break
        }
        return extra
    }

    private fun matchesSearchTokens(name: String, origName: String, tokens: List<String>): Boolean {
        if (tokens.isEmpty()) return true
        val hay = "$name $origName".lowercase(Locale.ROOT)
        return tokens.all { hay.contains(it) }
    }

    private fun relevanceScore(name: String, origName: String, qLower: String): Int {
        val n = name.lowercase(Locale.ROOT)
        val o = origName.lowercase(Locale.ROOT)
        return when {
            n == qLower || o == qLower -> 0
            n.startsWith(qLower) || o.startsWith(qLower) -> 1
            n.contains(qLower) || o.contains(qLower) -> 2
            else -> 3
        }
    }

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> {
        val cat = categoryId.ifBlank { "*" }
        val collected = ArrayList<VodItem>()
        val seen = HashSet<String>()
        var hasMore = false
        for (p in page..(page + 2)) {
            val js = callJs("vod", "get_ordered_list", "category" to cat, "p" to p.toString(), "sortby" to "added")
            val rows = extractArray(js)
            if (rows.isEmpty()) { hasMore = false; break }
            val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
            for (r in rows) {
                mapVod(r)?.let {
                    if (seen.add(it.id)) {
                        collected.add(it)
                        synchronized(knownVod) { knownVod[it.id] = it }
                    }
                }
            }
            hasMore = total == 0 || p * 14 < total
            if (!hasMore) break
        }
        return collected to hasMore
    }

    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> {
        val cat = categoryId.ifBlank { "*" }
        val collected = ArrayList<SeriesItem>()
        val seen = HashSet<String>()
        var hasMore = false
        for (p in page..(page + 2)) {
            val js = callJs("series", "get_ordered_list", "category" to cat, "p" to p.toString(), "sortby" to "added")
            val rows = extractArray(js)
            if (rows.isEmpty()) { hasMore = false; break }
            val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
            for (r in rows) {
                mapSeries(r)?.let {
                    if (seen.add(it.id)) {
                        collected.add(it)
                        synchronized(knownSeries) { knownSeries[it.id] = it }
                    }
                }
            }
            hasMore = total == 0 || p * 14 < total
            if (!hasMore) break
        }
        return collected to hasMore
    }

    override suspend fun searchVod(query: String): List<VodItem> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val qLower = q.lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<VodItem>()
        val seen = HashSet<String>()

        for (catParam in listOf("*", "0")) {
            for (page in 1..4) {
                val rows = runCatching {
                    extractArray(callJs("vod", "get_ordered_list", "category" to catParam, "search" to q, "p" to page.toString(), "sortby" to "added"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var matchedOnPage = 0
                for (r in rows) {
                    val item = mapVod(r) ?: continue
                    synchronized(knownVod) { knownVod[item.id] = item }
                    if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                        matchedOnPage++
                        if (seen.add(item.id)) out.add(item)
                    }
                }
                if (matchedOnPage == 0) break
            }
            if (out.isNotEmpty()) break
        }

        // Merge any cached local matches
        val cachedMatches = synchronized(knownVod) {
            knownVod.values.filter { matchesSearchTokens(it.name, it.originalName, tokens) }
        }
        for (item in cachedMatches) {
            if (seen.add(item.id)) out.add(item)
        }

        return out.sortedWith(compareBy<VodItem> { relevanceScore(it.name, it.originalName, qLower) }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(150)
    }

    override suspend fun searchSeries(query: String): List<SeriesItem> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val qLower = q.lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<SeriesItem>()
        val seen = HashSet<String>()

        // Path 1: Standard Stalker series search with both "*" and "0" category params + strict token verification
        for (catParam in listOf("*", "0")) {
            for (page in 1..4) {
                val rows = runCatching {
                    extractArray(
                        callJs(
                            "series", "get_ordered_list",
                            "category" to catParam,
                            "search" to q,
                            "p" to page.toString(),
                            "sortby" to "added"
                        )
                    )
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var matchedOnPage = 0
                for (r in rows) {
                    val item = mapSeries(r) ?: continue
                    synchronized(knownSeries) { knownSeries[item.id] = item }
                    if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                        matchedOnPage++
                        if (seen.add(item.id)) out.add(item)
                    }
                }
                if (matchedOnPage == 0) break
            }
            if (out.isNotEmpty()) break
        }

        // Path 2: Ministra v5+ portals that require explicit movie_id=0 / season_id=0 / episode_id=0 for series search
        if (out.isEmpty()) {
            for (catParam in listOf("*", "0")) {
                for (page in 1..3) {
                    val rows = runCatching {
                        extractArray(
                            callJs(
                                "series", "get_ordered_list",
                                "category" to catParam,
                                "movie_id" to "0",
                                "season_id" to "0",
                                "episode_id" to "0",
                                "search" to q,
                                "p" to page.toString(),
                                "sortby" to "added"
                            )
                        )
                    }.getOrDefault(emptyList())
                    if (rows.isEmpty()) break
                    var matchedOnPage = 0
                    for (r in rows) {
                        val item = mapSeries(r) ?: continue
                        synchronized(knownSeries) { knownSeries[item.id] = item }
                        if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                            matchedOnPage++
                            if (seen.add(item.id)) out.add(item)
                        }
                    }
                    if (matchedOnPage == 0) break
                }
                if (out.isNotEmpty()) break
            }
        }

        // Path 3: Portals that host series inside type=vod with is_series=1
        if (out.isEmpty()) {
            for (page in 1..3) {
                val rows = runCatching {
                    extractArray(callJs("vod", "get_ordered_list", "category" to "*", "search" to q, "p" to page.toString(), "sortby" to "added"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var matchedOnPage = 0
                for (r in rows) {
                    val isSer = r.optString("is_series", "0") == "1" || r.optInt("is_series", 0) == 1
                    if (!isSer) continue
                    val item = mapSeries(r) ?: continue
                    synchronized(knownSeries) { knownSeries[item.id] = item }
                    if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                        matchedOnPage++
                        if (seen.add(item.id)) out.add(item)
                    }
                }
                if (matchedOnPage == 0) break
            }
        }

        // Path 4: Merge any matches from locally cached series
        val cachedMatches = synchronized(knownSeries) {
            knownSeries.values.filter { matchesSearchTokens(it.name, it.originalName, tokens) }
        }
        for (item in cachedMatches) {
            if (seen.add(item.id)) out.add(item)
        }

        return out.sortedWith(compareBy<SeriesItem> { relevanceScore(it.name, it.originalName, qLower) }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(150)
    }

    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> {
        var rows = runCatching {
            extractArray(callJs("series", "get_ordered_list", "movie_id" to series.id, "season_id" to "0", "episode_id" to "0", "p" to "1", "sortby" to "added"))
        }.getOrDefault(emptyList())
        if (rows.isEmpty()) {
            rows = runCatching {
                extractArray(callJs("vod", "get_ordered_list", "movie_id" to series.id, "season_id" to "0", "episode_id" to "0", "p" to "1", "sortby" to "added"))
            }.getOrDefault(emptyList())
        }

        val out = ArrayList<SeasonItem>()
        rows.forEachIndexed { idx, r ->
            val rawId = r.optString("id", "").trim()
            val seasonId = rawId.ifEmpty { "s_${series.id}_${idx + 1}" }
            val name = SharedHttp.pickCleanTitle(r.optString("name", ""), r.optString("title", ""), fallback = "Season ${idx + 1}")
            val num = r.optInt("season_number", 0).takeIf { it > 0 }
                ?: Regex("\\d+").find(name)?.value?.toIntOrNull()
                ?: (idx + 1)
            val seasonCmd = r.optString("cmd", "").trim()

            // PC v5.2 logic: parse embedded "series": [1,2,3...] or [{...}] episode array directly inside season row!
            val preloaded = ArrayList<EpisodeItem>()
            val rawSeriesArr = r.optJSONArray("series")
            if (rawSeriesArr != null && rawSeriesArr.length() > 0) {
                for (ei in 0 until rawSeriesArr.length()) {
                    val elem = rawSeriesArr.opt(ei)
                    if (elem is JSONObject) {
                        val epId = elem.optString("id", "").trim().ifEmpty { "${seasonId}_ep_${ei + 1}" }
                        val epNum = elem.optInt("episode", elem.optInt("series_number", elem.optInt("number", ei + 1)))
                        val epTitle = SharedHttp.pickCleanTitle(
                            elem.optString("name", ""),
                            elem.optString("title", ""),
                            fallback = "Episode $epNum"
                        )
                        val epCmd = elem.optString("cmd", "").trim().ifEmpty { seasonCmd }
                        preloaded.add(
                            EpisodeItem(
                                serverId = serverId,
                                seriesId = series.id,
                                seasonNumber = num,
                                episodeNumber = epNum,
                                id = epId,
                                title = epTitle,
                                cmd = epCmd
                            )
                        )
                    } else if (elem != null) {
                        val epNumStr = elem.toString().trim()
                        val epNum = epNumStr.toIntOrNull() ?: (ei + 1)
                        preloaded.add(
                            EpisodeItem(
                                serverId = serverId,
                                seriesId = series.id,
                                seasonNumber = num,
                                episodeNumber = epNum,
                                id = "${seasonId}_ep_$epNum",
                                title = "Episode $epNum",
                                cmd = seasonCmd
                            )
                        )
                    }
                }
            }

            out.add(
                SeasonItem(
                    id = seasonId,
                    seasonNumber = num,
                    name = if (preloaded.isNotEmpty()) "$name (${preloaded.size})" else name,
                    cmd = seasonCmd,
                    preloadedEpisodes = preloaded.sortedBy { it.episodeNumber }
                )
            )
        }
        return out
    }

    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> {
        if (season.preloadedEpisodes.isNotEmpty()) return season.preloadedEpisodes

        val collected = ArrayList<EpisodeItem>()
        val seen = HashSet<String>()
        for (reqType in listOf("series", "vod")) {
            for (page in 1..6) {
                val rows = runCatching {
                    extractArray(
                        callJs(reqType, "get_ordered_list", "movie_id" to series.id, "season_id" to season.id, "episode_id" to "0", "p" to page.toString(), "sortby" to "added")
                    )
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var added = 0
                rows.forEachIndexed { idx, r ->
                    // Skip rows that are actually seasons echoed back by the portal
                    if (r.optString("is_season", "0") == "1") return@forEachIndexed
                    val rawId = r.optString("id", "").trim()
                    val epId = rawId.ifEmpty { "${season.id}_p${page}_$idx" }
                    val num = r.optInt("series_number", r.optInt("episode", r.optInt("episode_number", collected.size + 1)))
                    val epTitle = SharedHttp.pickCleanTitle(
                        r.optString("name", ""),
                        r.optString("o_name", ""),
                        r.optString("title", ""),
                        fallback = "Episode $num"
                    )
                    val epCmd = r.optString("cmd", "").trim().ifEmpty { season.cmd }
                    val dedupKey = "$epId|$num|$epTitle"
                    if (seen.add(dedupKey)) {
                        collected.add(
                            EpisodeItem(
                                serverId = serverId,
                                seriesId = series.id,
                                seasonNumber = season.seasonNumber,
                                episodeNumber = num,
                                id = epId,
                                title = epTitle,
                                cmd = epCmd
                            )
                        )
                        added++
                    }
                }
                if (added == 0 || rows.size < 14) break
            }
            if (collected.isNotEmpty()) break
        }
        return collected.sortedBy { it.episodeNumber }
    }

    private fun mapVod(r: JSONObject): VodItem? {
        val id = r.optString("id", "").trim()
        if (id.isEmpty()) return null
        val catId = r.optString("category_id", r.optString("cat_id", ""))
        val origName = SharedHttp.pickCleanTitle(
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            fallback = ""
        )
        val displayName = SharedHttp.pickCleanTitle(
            r.optString("name", ""),
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            r.optString("alias", ""),
            fallback = "Movie #$id"
        )
        return VodItem(
            serverId = serverId,
            id = id,
            name = displayName,
            originalName = origName.ifBlank { displayName },
            categoryId = catId,
            categoryName = vodCatMap[catId] ?: r.optString("category_name", ""),
            posterUrl = resolveAbsoluteUrl(r.optString("screenshot_uri", r.optString("poster", r.optString("logo", "")))),
            year = r.optString("year", ""),
            rating = r.optString("rating_imdb", r.optString("rating_kinopoisk", "")),
            description = r.optString("description", r.optString("descr", r.optString("plot", ""))),
            cmd = r.optString("cmd", "")
        )
    }

    private fun mapSeries(r: JSONObject): SeriesItem? {
        val id = r.optString("id", "").trim()
        if (id.isEmpty()) return null
        val catId = r.optString("category_id", r.optString("cat_id", ""))
        val origName = SharedHttp.pickCleanTitle(
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            fallback = ""
        )
        val displayName = SharedHttp.pickCleanTitle(
            r.optString("name", ""),
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            r.optString("alias", ""),
            fallback = "Series #$id"
        )
        return SeriesItem(
            serverId = serverId,
            id = id,
            name = displayName,
            originalName = origName.ifBlank { displayName },
            categoryId = catId,
            categoryName = seriesCatMap[catId] ?: r.optString("category_name", ""),
            posterUrl = resolveAbsoluteUrl(r.optString("screenshot_uri", r.optString("poster", r.optString("logo", "")))),
            year = r.optString("year", ""),
            rating = r.optString("rating_imdb", r.optString("rating_kinopoisk", "")),
            description = r.optString("description", r.optString("descr", r.optString("plot", ""))),
            cmd = r.optString("cmd", "")
        )
    }

    private suspend fun tryCreateLink(type: String, cmd: String, seriesNum: String = ""): String {
        val cleanCmd = cmd.trim()
        if (cleanCmd.isEmpty()) return ""

        val attempts: List<Array<Pair<String, String>>> = listOf(
            arrayOf(
                "cmd" to cleanCmd,
                "series" to seriesNum,
                "forced_storage" to "undefined",
                "disable_ad" to "0",
                "download" to "0"
            ),
            arrayOf(
                "cmd" to cleanCmd,
                "series" to seriesNum,
                "forced_storage" to "0",
                "disable_ad" to "0",
                "download" to "0",
                "force_ch_link_check" to "0"
            ),
            if (seriesNum.isNotEmpty()) arrayOf("cmd" to cleanCmd, "series" to seriesNum)
            else arrayOf("cmd" to cleanCmd)
        )

        for (args in attempts) {
            val js = runCatching { callJs(type, "create_link", *args) }.getOrNull() ?: continue
            val raw = when (js) {
                is JSONObject -> js.optString("cmd", "").trim()
                is String -> js.trim()
                else -> ""
            }
            val url = extractHttpUrl(raw)
            if (url.isNotEmpty()) return url
        }
        return ""
    }

    private fun extractHttpUrl(raw: String): String {
        var s = raw.replace("\\/", "/").trim()
        val idx = s.indexOf("http://").takeIf { it >= 0 }
            ?: s.indexOf("https://").takeIf { it >= 0 }
            ?: s.indexOf("rtsp://")
        if (idx < 0) return ""
        s = s.substring(idx).trim()
        val spaceIdx = s.indexOf(' ')
        if (spaceIdx > 0) {
            val tail = s.substring(spaceIdx + 1).trim()
            if (tail.startsWith("-") || tail.startsWith("http", true)) {
                s = s.substring(0, spaceIdx)
            } else {
                s = s.replace(" ", "%20")
            }
        }
        if (s.startsWith("http://localhost", true) || s.startsWith("http://127.0.0.1", true)) {
            runCatching {
                val portalUri = URI(endpointUrl)
                val targetUri = URI(s)
                val pathAndQuery = (targetUri.rawPath ?: "") + (targetUri.rawQuery?.let { "?$it" } ?: "")
                s = "${portalUri.scheme}://${portalUri.authority}$pathAndQuery"
            }
        }
        return s.trim()
    }

    private fun resolveAbsoluteUrl(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty() || s.startsWith("http://") || s.startsWith("https://")) return s
        return try {
            val u = URI(endpointUrl)
            "${u.scheme}://${u.authority}/${s.trimStart('/')}"
        } catch (_: Exception) {
            s
        }
    }

    override suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>> {
        var url = runCatching { tryCreateLink("itv", channel.cmd) }.getOrDefault("")
        if (url.isEmpty()) {
            refreshSession()
            url = runCatching { tryCreateLink("itv", channel.cmd) }.getOrDefault("")
        }
        if (url.isEmpty()) url = extractHttpUrl(channel.cmd)
        if (url.isEmpty()) throw IllegalStateException("Portal did not return a playable stream URL for ${channel.name}")
        return url to buildStreamHeaders()
    }

    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> {
        val headers = buildStreamHeaders()

        // IMPORTANT: Never send an extra Range/HEAD HTTP probe on a Stalker create_link URL,
        // because many Stalker portals issue single-use play_tokens! Return the fresh URL directly.
        suspend fun resolveAttempt(): String {
            val rawCmd = item.cmd.trim()

            // 1. Direct create_link with the movie's cmd (fastest path on most Stalker portals)
            if (rawCmd.isNotEmpty()) {
                val u = tryCreateLink("vod", rawCmd, "")
                if (u.isNotEmpty()) return u
            }

            // 2. Ministra v5+ movie_id -> file list lookup (real file_id often differs from movie_id)
            val fileRows = runCatching {
                extractArray(callJs("vod", "get_ordered_list", "movie_id" to item.id, "season_id" to "0", "episode_id" to "0", "p" to "1"))
            }.getOrDefault(emptyList())

            for (row in fileRows) {
                val fCmd = row.optString("cmd", "").trim()
                val fId = row.optString("id", "").trim()
                if (fCmd.isNotEmpty()) {
                    val u = tryCreateLink("vod", fCmd, "")
                    if (u.isNotEmpty()) return u
                    val direct = extractHttpUrl(fCmd)
                    if (direct.isNotEmpty()) return direct
                }
                if (fId.isNotEmpty()) {
                    val u = tryCreateLink("vod", "/media/file_$fId.mpg", "")
                    if (u.isNotEmpty()) return u
                }
            }

            // 3. Classic Stalker /media/file_<movie_id>.mpg fallback
            if (item.id.isNotBlank()) {
                val u = tryCreateLink("vod", "/media/file_${item.id}.mpg", "")
                if (u.isNotEmpty()) return u
            }

            // 4. Direct HTTP URL embedded in item.cmd (if portal returns direct links)
            return extractHttpUrl(rawCmd)
        }

        var url = resolveAttempt()
        if (url.isEmpty()) {
            refreshSession()
            url = resolveAttempt()
        }
        if (url.isEmpty()) {
            throw IllegalStateException("Portal did not return a playable VOD URL for ${item.name}")
        }
        return url to headers
    }

    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> {
        val baseCmd = episode.cmd.trim().ifBlank { "/media/file_${episode.id}.mpg" }
        val epNum = episode.episodeNumber.toString()

        suspend fun resolveAttempt(): String {
            var u = tryCreateLink("vod", baseCmd, epNum)
            if (u.isNotEmpty()) return u
            u = tryCreateLink("series", baseCmd, epNum)
            if (u.isNotEmpty()) return u
            if (episode.id.isNotBlank()) {
                u = tryCreateLink("vod", "/media/file_${episode.id}.mpg", epNum)
                if (u.isNotEmpty()) return u
            }
            return extractHttpUrl(baseCmd)
        }

        var url = resolveAttempt()
        if (url.isEmpty()) {
            refreshSession()
            url = resolveAttempt()
        }
        if (url.isEmpty()) throw IllegalStateException("Portal did not return a playable episode URL")
        return url to buildStreamHeaders()
    }

    override suspend fun getRadioChannels(): List<ChannelItem> {
        val out = ArrayList<ChannelItem>()
        val seen = HashSet<String>()

        fun parseRadioRow(r: JSONObject): ChannelItem? {
            val id = r.optString("id", "").trim()
            val cmd = r.optString("cmd", "").trim()
            if (id.isEmpty() || cmd.isEmpty()) return null
            val name = SharedHttp.pickCleanTitle(
                r.optString("name", ""),
                r.optString("title", ""),
                fallback = "Radio $id"
            )
            val rawGroup = r.optString("genre_name", "")
                .ifBlank { r.optString("category_name", "") }
                .ifBlank { r.optString("country", "") }
                .trim()
            val detectedCountry = ChannelNormalizer.detectCountry(name, rawGroup, "")
            val catName = when {
                rawGroup.isNotEmpty() -> rawGroup
                detectedCountry.isNotEmpty() -> detectedCountry
                else -> "Radio"
            }
            return ChannelItem(
                serverId = serverId,
                id = "radio_$id",
                name = name,
                categoryId = catName,
                categoryName = catName,
                logoUrl = resolveAbsoluteUrl(r.optString("logo", "")),
                cmd = cmd,
                tvgName = name,
                countryHint = detectedCountry,
                isSports = false,
                isRadio = true
            )
        }

        // 1. Dedicated Stalker "radio" module
        val bulkRows = runCatching { extractArray(callJs("radio", "get_all_channels")) }.getOrDefault(emptyList())
        if (bulkRows.isNotEmpty()) {
            for (r in bulkRows) {
                parseRadioRow(r)?.let { if (seen.add(it.id)) out.add(it) }
            }
        } else {
            for (page in 1..12) {
                val rows = runCatching {
                    extractArray(callJs("radio", "get_ordered_list", "p" to page.toString(), "sortby" to "number"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var added = 0
                for (r in rows) {
                    parseRadioRow(r)?.let { if (seen.add(it.id)) { out.add(it); added++ } }
                }
                if (added == 0 || rows.size < 14) break
            }
        }

        // 2. Also gather any radio stations stored inside Live TV radio categories
        for (ch in cachedLive) {
            val catLow = ch.categoryName.lowercase(Locale.ROOT)
            val nameLow = ch.name.lowercase(Locale.ROOT)
            if (catLow.contains("radio") || catLow.contains("רדיו") || nameLow.startsWith("radio ")) {
                val group = ch.categoryName.ifBlank { ch.countryHint.ifBlank { "Radio" } }
                if (seen.add(ch.id)) {
                    out.add(ch.copy(categoryId = group, categoryName = group, isRadio = true))
                }
            }
        }
        return out
    }

    override suspend fun resolveRadioUrl(channel: ChannelItem): Pair<String, Map<String, String>> {
        val headers = buildStreamHeaders()
        suspend fun attempt(): String {
            var u = tryCreateLink("radio", channel.cmd)
            if (u.isNotEmpty()) return u
            u = tryCreateLink("itv", channel.cmd)
            if (u.isNotEmpty()) return u
            return extractHttpUrl(channel.cmd)
        }
        var url = attempt()
        if (url.isEmpty()) {
            refreshSession()
            url = attempt()
        }
        if (url.isEmpty()) throw IllegalStateException("Portal did not return a playable radio URL for ${channel.name}")
        return url to headers
    }

    override suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> {
        return try {
            val rows = extractArray(callJs("itv", "get_short_epg", "ch_id" to channel.id, "size" to "12"))
            parseStalkerEpgRows(rows)
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun fetchCatchupPrograms(channel: ChannelItem): List<EpgProgram> {
        val out = ArrayList<EpgProgram>()
        val seen = HashSet<String>()
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        val daysBack = ((channel.archiveHours / 24).coerceIn(1, 5))
        for (d in 0..daysBack) {
            val target = Calendar.getInstance().apply {
                timeInMillis = cal.timeInMillis
                add(Calendar.DAY_OF_YEAR, -d)
            }
            val dateStr = dateFmt.format(target.time)
            for (page in 1..8) {
                val rows = runCatching {
                    extractArray(callJs("epg", "get_simple_data_table", "ch_id" to channel.id, "date" to dateStr, "p" to page.toString()))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                val parsed = parseStalkerEpgRows(rows)
                var added = 0
                for (p in parsed) {
                    val key = "${p.startUtcMs}|${p.providerProgramId.ifBlank { p.title }}"
                    if (seen.add(key)) { out.add(p); added++ }
                }
                if (added == 0 || rows.size < 10) break
            }
        }
        val now = System.currentTimeMillis()
        return out.filter { it.endUtcMs <= now }.sortedByDescending { it.startUtcMs }
    }

    override suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? {
        val cmdCandidates = ArrayList<String>()
        if (program.providerCmd.isNotBlank()) cmdCandidates.add(program.providerCmd.trim())
        if (program.providerProgramId.isNotBlank()) cmdCandidates.add("auto /media/${program.providerProgramId.trim()}.mpg")

        for (c in cmdCandidates) {
            for (reqType in listOf("tv_archive", "itv")) {
                val u = runCatching { tryCreateLink(reqType, c, "") }.getOrDefault("")
                if (u.isNotEmpty()) return u to buildStreamHeaders()
            }
        }

        // Fallback: rewrite Xtream-backed live URL into timeshift URL
        val liveUrl = runCatching { resolveLiveUrl(channel).first }.getOrDefault("")
        val m = Regex("^(https?://[^/]+)(?:/live)?/([^/]+)/([^/]+)/(\\d+)(?:\\.([a-z0-9]+))?", RegexOption.IGNORE_CASE).find(liveUrl)
        if (m != null) {
            val durMin = ((program.endUtcMs - program.startUtcMs) / 60_000L).coerceAtLeast(5L)
            val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val startStr = fmt.format(Date(program.startUtcMs))
            val ext = m.groupValues[5].ifBlank { "ts" }
            val url = "${m.groupValues[1]}/timeshift/${m.groupValues[2]}/${m.groupValues[3]}/$durMin/$startStr/${m.groupValues[4]}.$ext"
            return url to buildStreamHeaders()
        }
        return null
    }

    private fun parseStalkerEpgRows(rows: List<JSONObject>): List<EpgProgram> {
        val out = ArrayList<EpgProgram>(rows.size)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        for (r in rows) {
            val startMs = r.optLong("start_timestamp", 0L).takeIf { it > 0L }?.times(1000L)
                ?: runCatching { fmt.parse(r.optString("time", ""))?.time }.getOrNull() ?: continue
            val stopMs = r.optLong("stop_timestamp", 0L).takeIf { it > 0L }?.times(1000L)
                ?: runCatching { fmt.parse(r.optString("time_to", ""))?.time }.getOrNull() ?: continue
            val title = r.optString("name", r.optString("title", "")).trim()
            if (title.isNotEmpty() && stopMs > startMs) {
                out.add(
                    EpgProgram(
                        startUtcMs = startMs,
                        endUtcMs = stopMs,
                        title = title,
                        description = r.optString("descr", r.optString("description", "")),
                        category = "",
                        sourceLabel = "Provider",
                        providerProgramId = r.optString("id", ""),
                        providerCmd = r.optString("cmd", "")
                    )
                )
            }
        }
        return out.sortedBy { it.startUtcMs }
    }
}
