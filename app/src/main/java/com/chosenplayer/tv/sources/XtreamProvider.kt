package com.chosenplayer.tv.sources

import android.util.Base64
import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class XtreamProvider(
    private val serverId: String,
    rawUrl: String,
    private val username: String,
    private val password: String
) : SourceProvider {

    override val type: SourceType = SourceType.XTREAM
    override var expiryText: String = ""
        private set

    private val baseUrl: String
    override val providerEpgUrls: List<String>

    private val liveCatMap = LinkedHashMap<String, String>()
    private val vodCatMap = LinkedHashMap<String, String>()
    private val seriesCatMap = LinkedHashMap<String, String>()

    @Volatile private var cachedLive: List<ChannelItem> = emptyList()
    @Volatile private var cachedVod: List<VodItem>? = null
    @Volatile private var cachedSeries: List<SeriesItem>? = null

    init {
        val clean = rawUrl.trim().trimEnd('/')
        baseUrl = if (clean.endsWith("/player_api.php", ignoreCase = true)) {
            clean.substring(0, clean.length - "/player_api.php".length)
        } else {
            clean
        }
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        providerEpgUrls = listOf("$baseUrl/xmltv.php?username=$uEnc&password=$pEnc")
    }

    private fun apiUrl(action: String?, extra: String = ""): String {
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        val actPart = if (action.isNullOrBlank()) "" else "&action=$action"
        return "$baseUrl/player_api.php?username=$uEnc&password=$pEnc$actPart$extra"
    }

    private suspend fun getText(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ChosenPlayer/1.1 (AndroidTV)")
            .build()
        SharedHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
    }

    override suspend fun connect(onProgress: (String) -> Unit) {
        onProgress("Authenticating Xtream...")
        val body = getText(apiUrl(null))
        val root = JSONObject(body)
        val userInfo = root.optJSONObject("user_info")
            ?: throw IllegalStateException("Xtream authentication failed")
        val status = userInfo.optString("status", "")
        if (status.isNotEmpty() && !status.equals("Active", ignoreCase = true)) {
            throw IllegalStateException("Account status: $status")
        }
        val expSec = userInfo.optString("exp_date", "").toLongOrNull() ?: 0L
        if (expSec > 0L) {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            expiryText = fmt.format(Date(expSec * 1000L))
        }

        onProgress("Loading categories...")
        getCategories("live")

        onProgress("Loading live channels...")
        cachedLive = loadAllLiveStreams()
    }

    override suspend fun getCategories(mediaType: String): List<CategoryInfo> {
        val action = when (mediaType) {
            "vod" -> "get_vod_categories"
            "series" -> "get_series_categories"
            else -> "get_live_categories"
        }
        val raw = getText(apiUrl(action)).trim()
        if (!raw.startsWith("[")) return emptyList()
        val arr = JSONArray(raw)
        val list = ArrayList<CategoryInfo>(arr.length())
        val map = LinkedHashMap<String, String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("category_id", "").trim()
            val name = o.optString("category_name", "").trim()
            if (id.isNotEmpty()) {
                list.add(CategoryInfo(id = id, name = name.ifEmpty { "Category $id" }, mediaType = mediaType))
                map[id] = name
            }
        }
        when (mediaType) {
            "vod" -> { vodCatMap.clear(); vodCatMap.putAll(map) }
            "series" -> { seriesCatMap.clear(); seriesCatMap.putAll(map) }
            else -> { liveCatMap.clear(); liveCatMap.putAll(map) }
        }
        return list
    }

    private suspend fun loadAllLiveStreams(): List<ChannelItem> {
        val raw = getText(apiUrl("get_live_streams")).trim()
        if (!raw.startsWith("[")) return emptyList()
        val arr = JSONArray(raw)
        val list = ArrayList<ChannelItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("stream_id", "").trim()
            if (id.isEmpty()) continue
            val name = o.optString("name", "Channel $id").trim()
            val catId = o.optString("category_id", "")
            val catName = liveCatMap[catId] ?: ""
            val epgId = o.optString("epg_channel_id", "")
            val logo = o.optString("stream_icon", "")
            val hasArchive = o.optInt("tv_archive", 0) == 1 || o.optInt("tv_archive_duration", 0) > 0
            val archiveDays = o.optInt("tv_archive_duration", 0)
            val streamUrl = "$baseUrl/live/${URLEncoder.encode(username, "UTF-8")}/${URLEncoder.encode(password, "UTF-8")}/$id.ts"
            list.add(
                ChannelItem(
                    serverId = serverId,
                    id = id,
                    name = name,
                    categoryId = catId,
                    categoryName = catName,
                    logoUrl = logo,
                    streamUrl = streamUrl,
                    tvgId = epgId,
                    tvgName = name,
                    countryHint = ChannelNormalizer.detectCountry(name, catName, epgId),
                    isSports = ChannelNormalizer.isSportsChannel(name, catName),
                    hasArchive = hasArchive,
                    archiveHours = if (hasArchive) (if (archiveDays > 0) archiveDays * 24 else 72) else 0
                )
            )
        }
        return list
    }

    override suspend fun getLiveChannels(categoryId: String): List<ChannelItem> {
        if (cachedLive.isEmpty()) cachedLive = loadAllLiveStreams()
        if (categoryId.isBlank() || categoryId == "*") return cachedLive
        return cachedLive.filter { it.categoryId == categoryId }
    }

    private suspend fun ensureVodCache(): List<VodItem> {
        cachedVod?.let { return it }
        if (vodCatMap.isEmpty()) runCatching { getCategories("vod") }
        val raw = getText(apiUrl("get_vod_streams")).trim()
        if (!raw.startsWith("[")) return emptyList()
        val arr = JSONArray(raw)
        val list = ArrayList<VodItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("stream_id", "").trim()
            if (id.isEmpty()) continue
            val name = SharedHttp.pickCleanTitle(
                o.optString("name", ""),
                o.optString("o_name", ""),
                o.optString("title", ""),
                fallback = "Movie #$id"
            )
            val catId = o.optString("category_id", "")
            val ext = o.optString("container_extension", "mp4").trim().trimStart('.').ifBlank { "mp4" }
            val streamUrl = "$baseUrl/movie/${URLEncoder.encode(username, "UTF-8")}/${URLEncoder.encode(password, "UTF-8")}/$id.$ext"
            list.add(
                VodItem(
                    serverId = serverId,
                    id = id,
                    name = name,
                    originalName = SharedHttp.pickCleanTitle(o.optString("o_name", ""), o.optString("title", ""), fallback = name),
                    categoryId = catId,
                    categoryName = vodCatMap[catId] ?: "",
                    posterUrl = o.optString("stream_icon", ""),
                    rating = o.optString("rating", ""),
                    streamUrl = streamUrl,
                    containerExtension = ext
                )
            )
        }
        cachedVod = list
        return list
    }

    private suspend fun ensureSeriesCache(): List<SeriesItem> {
        cachedSeries?.let { return it }
        if (seriesCatMap.isEmpty()) runCatching { getCategories("series") }
        val raw = getText(apiUrl("get_series")).trim()
        if (!raw.startsWith("[")) return emptyList()
        val arr = JSONArray(raw)
        val list = ArrayList<SeriesItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("series_id", "").trim()
            if (id.isEmpty()) continue
            val name = SharedHttp.pickCleanTitle(
                o.optString("name", ""),
                o.optString("o_name", ""),
                o.optString("title", ""),
                fallback = "Series #$id"
            )
            val catId = o.optString("category_id", "")
            list.add(
                SeriesItem(
                    serverId = serverId,
                    id = id,
                    name = name,
                    originalName = SharedHttp.pickCleanTitle(o.optString("o_name", ""), o.optString("title", ""), fallback = name),
                    categoryId = catId,
                    categoryName = seriesCatMap[catId] ?: "",
                    posterUrl = o.optString("cover", ""),
                    year = o.optString("releaseDate", "").take(4),
                    rating = o.optString("rating", ""),
                    description = o.optString("plot", "")
                )
            )
        }
        cachedSeries = list
        return list
    }

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> {
        val all = ensureVodCache()
        val scoped = if (categoryId.isBlank() || categoryId == "*") all else all.filter { it.categoryId == categoryId }
        val pageSize = 80
        val start = ((page - 1).coerceAtLeast(0)) * pageSize
        if (start >= scoped.size) return emptyList<VodItem>() to false
        val end = (start + pageSize).coerceAtMost(scoped.size)
        return scoped.subList(start, end) to (end < scoped.size)
    }

    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> {
        val all = ensureSeriesCache()
        val scoped = if (categoryId.isBlank() || categoryId == "*") all else all.filter { it.categoryId == categoryId }
        val pageSize = 80
        val start = ((page - 1).coerceAtLeast(0)) * pageSize
        if (start >= scoped.size) return emptyList<SeriesItem>() to false
        val end = (start + pageSize).coerceAtMost(scoped.size)
        return scoped.subList(start, end) to (end < scoped.size)
    }

    override suspend fun searchVod(query: String): List<VodItem> {
        val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return ensureVodCache().filter { item ->
            val hay = item.name.lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.take(150)
    }

    override suspend fun searchSeries(query: String): List<SeriesItem> {
        val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return ensureSeriesCache().filter { item ->
            val hay = item.name.lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.take(150)
    }

    private val seriesInfoCache = HashMap<String, JSONObject>()

    private suspend fun getSeriesInfoJson(seriesId: String): JSONObject {
        seriesInfoCache[seriesId]?.let { return it }
        val raw = getText(apiUrl("get_series_info", "&series_id=$seriesId"))
        val obj = JSONObject(raw)
        seriesInfoCache[seriesId] = obj
        return obj
    }

    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> {
        val obj = getSeriesInfoJson(series.id)
        val epsObj = obj.optJSONObject("episodes") ?: return emptyList()
        val list = ArrayList<SeasonItem>()
        val keys = epsObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val num = k.toIntOrNull() ?: 1
            list.add(SeasonItem(id = k, seasonNumber = num, name = "Season $num"))
        }
        return list.sortedBy { it.seasonNumber }
    }

    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> {
        val obj = getSeriesInfoJson(series.id)
        val epsObj = obj.optJSONObject("episodes") ?: return emptyList()
        val arr = epsObj.optJSONArray(season.id) ?: return emptyList()
        val list = ArrayList<EpisodeItem>(arr.length())
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val epId = e.optString("id", "").trim()
            if (epId.isEmpty()) continue
            val epNum = e.optInt("episode_num", i + 1)
            val title = e.optString("title", "Episode $epNum").trim()
            val ext = e.optString("container_extension", "mp4").trim().trimStart('.').ifBlank { "mp4" }
            val url = "$baseUrl/series/${URLEncoder.encode(username, "UTF-8")}/${URLEncoder.encode(password, "UTF-8")}/$epId.$ext"
            list.add(
                EpisodeItem(
                    serverId = serverId,
                    seriesId = series.id,
                    seasonNumber = season.seasonNumber,
                    episodeNumber = epNum,
                    id = epId,
                    title = title,
                    streamUrl = url,
                    containerExtension = ext
                )
            )
        }
        return list.sortedBy { it.episodeNumber }
    }

    override suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>> =
        channel.streamUrl to emptyMap()

    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> =
        item.streamUrl to emptyMap()

    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> =
        episode.streamUrl to emptyMap()

    override suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> =
        parseXtreamEpgAction("get_short_epg", "&stream_id=${channel.id}&limit=14")

    override suspend fun fetchCatchupPrograms(channel: ChannelItem): List<EpgProgram> {
        val all = parseXtreamEpgAction("get_simple_data_table", "&stream_id=${channel.id}")
        val now = System.currentTimeMillis()
        return all.filter { it.endUtcMs <= now }.sortedByDescending { it.startUtcMs }
    }

    private suspend fun parseXtreamEpgAction(action: String, extra: String): List<EpgProgram> {
        return try {
            val raw = getText(apiUrl(action, extra))
            val root = JSONObject(raw)
            val arr = root.optJSONArray("epg_listings") ?: return emptyList()
            val out = ArrayList<EpgProgram>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val startTs = o.optString("start_timestamp", "").toLongOrNull()?.times(1000L) ?: continue
                val stopTs = o.optString("stop_timestamp", "").toLongOrNull()?.times(1000L) ?: continue
                val title = decodeBase64Safe(o.optString("title", ""))
                val desc = decodeBase64Safe(o.optString("description", ""))
                if (title.isNotEmpty() && stopTs > startTs) {
                    out.add(EpgProgram(startTs, stopTs, title, desc, "", "Provider"))
                }
            }
            out.sortedBy { it.startUtcMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? {
        if (!channel.hasArchive) return null
        val mins = ((program.endUtcMs - program.startUtcMs) / 60000L).coerceAtLeast(10L)
        val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val startStr = fmt.format(Date(program.startUtcMs))
        val url = "$baseUrl/timeshift/${URLEncoder.encode(username, "UTF-8")}/${URLEncoder.encode(password, "UTF-8")}/$mins/$startStr/${channel.id}.ts"
        return url to emptyMap()
    }

    private fun decodeBase64Safe(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8).trim()
        } catch (_: Exception) {
            raw.trim()
        }
    }
}
