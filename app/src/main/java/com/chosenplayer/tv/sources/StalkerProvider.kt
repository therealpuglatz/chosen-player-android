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
import java.text.SimpleDateFormat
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
    private var cookieHeader: String = ""

    private val genreMap = LinkedHashMap<String, String>()
    private val vodCatMap = LinkedHashMap<String, String>()
    private val seriesCatMap = LinkedHashMap<String, String>()
    @Volatile private var cachedLive: List<ChannelItem> = emptyList()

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
                    connected = true
                    break
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Handshake error"
            }
        }
        if (!connected) throw IllegalStateException("Stalker handshake failed: $lastErr")

        onProgress("Loading MAG250 profile...")
        val profile = callJs(
            "stb", "get_profile",
            "hd" to "1",
            "stb_type" to "MAG250",
            "num_banks" to "2",
            "sn" to "0000000000000",
            "auth_second_step" to "1"
        ) as? JSONObject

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

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> {
        val js = callJs("vod", "get_ordered_list", "category" to categoryId.ifBlank { "*" }, "p" to page.toString(), "sortby" to "added")
        val rows = extractArray(js)
        val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
        val items = rows.mapNotNull { mapVod(it) }
        return items to (items.isNotEmpty() && (total == 0 || page * 14 < total))
    }

    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> {
        val js = callJs("series", "get_ordered_list", "category" to categoryId.ifBlank { "*" }, "p" to page.toString(), "sortby" to "added")
        val rows = extractArray(js)
        val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
        val items = rows.mapNotNull { mapSeries(it) }
        return items to (items.isNotEmpty() && (total == 0 || page * 14 < total))
    }

    override suspend fun searchVod(query: String): List<VodItem> {
        val out = ArrayList<VodItem>()
        val seen = HashSet<String>()
        for (page in 1..3) {
            val rows = extractArray(callJs("vod", "get_ordered_list", "category" to "*", "search" to query, "p" to page.toString(), "sortby" to "added"))
            if (rows.isEmpty()) break
            for (r in rows) mapVod(r)?.let { if (seen.add(it.id)) out.add(it) }
        }
        return out
    }

    override suspend fun searchSeries(query: String): List<SeriesItem> {
        val out = ArrayList<SeriesItem>()
        val seen = HashSet<String>()
        for (page in 1..3) {
            val rows = extractArray(callJs("series", "get_ordered_list", "category" to "*", "search" to query, "p" to page.toString(), "sortby" to "added"))
            if (rows.isEmpty()) break
            for (r in rows) mapSeries(r)?.let { if (seen.add(it.id)) out.add(it) }
        }
        return out
    }

    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> {
        val rows = extractArray(callJs("series", "get_ordered_list", "movie_id" to series.id, "p" to "1"))
        return rows.mapIndexed { idx, r ->
            val id = r.optString("id", (idx + 1).toString())
            val name = r.optString("name", "Season ${idx + 1}")
            val num = Regex("\\d+").find(name)?.value?.toIntOrNull() ?: (idx + 1)
            SeasonItem(id = id, seasonNumber = num, name = name, cmd = r.optString("cmd", ""))
        }
    }

    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> {
        val rows = extractArray(
            callJs("series", "get_ordered_list", "movie_id" to series.id, "season_id" to season.id, "p" to "1")
        )
        return rows.mapIndexed { idx, r ->
            val id = r.optString("id", "${season.id}_${idx + 1}")
            val num = r.optInt("series_number", idx + 1)
            EpisodeItem(
                serverId = serverId,
                seriesId = series.id,
                seasonNumber = season.seasonNumber,
                episodeNumber = num,
                id = id,
                title = r.optString("name", "Episode $num"),
                cmd = r.optString("cmd", season.cmd)
            )
        }
    }

    private fun mapVod(r: JSONObject): VodItem? {
        val id = r.optString("id", "").trim()
        if (id.isEmpty()) return null
        val catId = r.optString("category_id", "")
        return VodItem(
            serverId = serverId,
            id = id,
            name = r.optString("name", "").trim(),
            originalName = r.optString("o_name", "").trim(),
            categoryId = catId,
            categoryName = vodCatMap[catId] ?: "",
            posterUrl = resolveAbsoluteUrl(r.optString("screenshot_uri", "")),
            year = r.optString("year", ""),
            rating = r.optString("rating_imdb", ""),
            description = r.optString("description", ""),
            cmd = r.optString("cmd", "")
        )
    }

    private fun mapSeries(r: JSONObject): SeriesItem? {
        val id = r.optString("id", "").trim()
        if (id.isEmpty()) return null
        val catId = r.optString("category_id", "")
        return SeriesItem(
            serverId = serverId,
            id = id,
            name = r.optString("name", "").trim(),
            originalName = r.optString("o_name", "").trim(),
            categoryId = catId,
            categoryName = seriesCatMap[catId] ?: "",
            posterUrl = resolveAbsoluteUrl(r.optString("screenshot_uri", "")),
            year = r.optString("year", ""),
            rating = r.optString("rating_imdb", ""),
            description = r.optString("description", ""),
            cmd = r.optString("cmd", "")
        )
    }

    private suspend fun createLink(type: String, cmd: String, seriesNum: String = ""): String {
        val params = ArrayList<Pair<String, String>>()
        params.add("cmd" to cmd)
        if (seriesNum.isNotEmpty()) params.add("series" to seriesNum)
        val js = callJs(type, "create_link", *params.toTypedArray()) as? JSONObject
        val raw = js?.optString("cmd", "")?.trim() ?: cmd
        return cleanCmdToUrl(raw)
    }

    private fun cleanCmdToUrl(raw: String): String {
        val s = raw.trim()
        val idx = s.indexOf("http://").takeIf { it >= 0 } ?: s.indexOf("https://")
        return if (idx >= 0) s.substring(idx).trim() else s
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
        val url = runCatching { createLink("itv", channel.cmd) }.getOrElse { cleanCmdToUrl(channel.cmd) }
        return url to buildHeaders()
    }

    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> {
        val url = runCatching { createLink("vod", item.cmd) }.getOrElse { cleanCmdToUrl(item.cmd) }
        return url to buildHeaders()
    }

    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> {
        val url = runCatching {
            createLink("vod", episode.cmd, episode.episodeNumber.toString())
        }.getOrElse { cleanCmdToUrl(episode.cmd) }
        return url to buildHeaders()
    }

    override suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> {
        return try {
            val rows = extractArray(callJs("itv", "get_short_epg", "ch_id" to channel.id, "size" to "10"))
            val out = ArrayList<EpgProgram>(rows.size)
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            for (r in rows) {
                val startMs = r.optLong("start_timestamp", 0L).takeIf { it > 0L }?.times(1000L)
                    ?: runCatching { fmt.parse(r.optString("time", ""))?.time }.getOrNull() ?: continue
                val stopMs = r.optLong("stop_timestamp", 0L).takeIf { it > 0L }?.times(1000L)
                    ?: runCatching { fmt.parse(r.optString("time_to", ""))?.time }.getOrNull() ?: continue
                val title = r.optString("name", "").trim()
                if (title.isNotEmpty() && stopMs > startMs) {
                    out.add(EpgProgram(startMs, stopMs, title, r.optString("descr", ""), "", "Provider"))
                }
            }
            out.sortedBy { it.startUtcMs }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
