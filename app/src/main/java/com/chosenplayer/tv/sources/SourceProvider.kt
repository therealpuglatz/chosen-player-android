package com.chosenplayer.tv.sources

import com.chosenplayer.tv.model.*
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object SharedHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}

interface SourceProvider {
    val type: SourceType
    val expiryText: String
    val providerEpgUrls: List<String>

    suspend fun connect(onProgress: (String) -> Unit = {})
    suspend fun getCategories(mediaType: String): List<CategoryInfo>
    suspend fun getLiveChannels(categoryId: String = "*"): List<ChannelItem>
    suspend fun getVodItems(categoryId: String = "*", page: Int = 1): Pair<List<VodItem>, Boolean>
    suspend fun getSeriesItems(categoryId: String = "*", page: Int = 1): Pair<List<SeriesItem>, Boolean>
    suspend fun searchVod(query: String): List<VodItem>
    suspend fun searchSeries(query: String): List<SeriesItem>
    suspend fun getSeasons(series: SeriesItem): List<SeasonItem>
    suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem>

    suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>>
    suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>>
    suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>>

    suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> = emptyList()
    suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? = null
}
