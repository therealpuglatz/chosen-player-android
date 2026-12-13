package com.chosenplayer.tv.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.File
import java.util.concurrent.TimeUnit

data class MediaTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean
)

data class PlayerProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

data class PlayerUiState(
    val title: String = "",
    val subtitle: String = "",
    val isLive: Boolean = true,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String? = null,
    val resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    val audioTracks: List<MediaTrackOption> = emptyList(),
    val subtitleTracks: List<MediaTrackOption> = emptyList()
)

@OptIn(UnstableApi::class)
class ChosenExoPlayer(private val context: Context) {

    companion object {
        private const val UA_VLC = "VLC/3.0.20 LibVLC/3.0.20"
        private const val UA_LAVF = "Lavf/60.16.100"
        private const val UA_CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    private val streamHttpClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    // Dual HTTP stacks: OkHttp + Android native DefaultHttpDataSource (fixes 403/405 on picky IPTV load balancers!)
    private val okHttpFactory = OkHttpDataSource.Factory(streamHttpClient)
        .setUserAgent(UA_VLC)

    private val nativeHttpFactory = DefaultHttpDataSource.Factory()
        .setUserAgent(UA_VLC)
        .setConnectTimeoutMs(12_000)
        .setReadTimeoutMs(20_000)
        .setAllowCrossProtocolRedirects(true)

    @Volatile private var useNativeHttp: Boolean = false

    private val dynamicHttpFactory = DataSource.Factory {
        if (useNativeHttp) nativeHttpFactory.createDataSource() else okHttpFactory.createDataSource()
    }

    private val dataSourceFactory = DefaultDataSource.Factory(context, dynamicHttpFactory)

    // Smooth MPEG-TS extraction for IPTV streams with non-IDR keyframes (prevents periodic Live TV freezes!)
    private val extractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )

    private val renderersFactory = DefaultRenderersFactory(context)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true)

    private val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(2))

    private val audioAttrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(mediaSourceFactory)
        .setAudioAttributes(audioAttrs, true)
        .setHandleAudioBecomingNoisy(true)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 15_000,
                    /* maxBufferMs = */ 50_000,
                    /* bufferForPlaybackMs = */ 1_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 2_500
                )
                .setBackBuffer(5_000, false)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        )
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state

    private val _progress = MutableStateFlow(PlayerProgress())
    val progress: StateFlow<PlayerProgress> = _progress

    private var currentUrl: String = ""
    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentSubtitleFile: File? = null
    private var currentSubtitleLang: String = "he"
    private var currentStartPosMs: Long = 0L
    private var retryStage: Int = 0
    private var hasRenderedReadyForCurrent: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stallWatchdog = Runnable {
        if (currentUrl.startsWith("http", ignoreCase = true) && !hasRenderedReadyForCurrent && _state.value.isBuffering) {
            if (!tryNextFallbackProfile(408)) {
                showError("Stream timed out — server did not send video data")
            }
        }
    }

    private fun armStallWatchdog() {
        mainHandler.removeCallbacks(stallWatchdog)
        mainHandler.postDelayed(stallWatchdog, 11_000L)
    }

    private fun cancelStallWatchdog() {
        mainHandler.removeCallbacks(stallWatchdog)
    }

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = readSafeDurationMs()
                if (dur > 0L && dur != _progress.value.durationMs) {
                    _progress.value = _progress.value.copy(durationMs = dur)
                }
                if (playbackState == Player.STATE_READY) {
                    hasRenderedReadyForCurrent = true
                    cancelStallWatchdog()
                    if (_state.value.errorMessage != null) {
                        _state.value = _state.value.copy(errorMessage = null)
                    }
                } else if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                    cancelStallWatchdog()
                }
                _state.value = _state.value.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    isPlaying = exoPlayer.isPlaying
                )
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val dur = readSafeDurationMs()
                if (dur > 0L && dur != _progress.value.durationMs) {
                    _progress.value = _progress.value.copy(durationMs = dur)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPlaying = isPlaying)
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTracks(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelStallWatchdog()
                val httpCode = extractHttpResponseCode(error)
                // Automatically retry 401/403/405/404/408 across alternate IPTV header/HTTP stacks!
                if (currentUrl.startsWith("http", ignoreCase = true) && tryNextFallbackProfile(httpCode)) {
                    return
                }
                val causeMsg = error.cause?.message?.take(120)
                val detail = listOfNotNull(error.errorCodeName, causeMsg).joinToString(": ")
                _state.value = _state.value.copy(
                    isBuffering = false,
                    isPlaying = false,
                    errorMessage = detail
                )
            }
        })
    }

    private fun extractHttpResponseCode(error: PlaybackException): Int? {
        var cur: Throwable? = error.cause
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
            depth++
        }
        return null
    }

    private fun tryNextFallbackProfile(httpCode: Int?): Boolean {
        val isHttpAccessOrMethodErr = httpCode in listOf(401, 403, 404, 405, 406, 408, 429, 500, 502, 503)
        if (!isHttpAccessOrMethodErr && retryStage >= 2) return false

        retryStage++
        val st = _state.value
        val nextUrl: String
        val nextHeaders: Map<String, String>
        val nextNative: Boolean

        when (retryStage) {
            1 -> {
                // Profile 1: Native Android HttpURLConnection + clean VLC User-Agent (fixes most 403 & 405!)
                nextNative = true
                nextUrl = currentUrl
                nextHeaders = mapOf("User-Agent" to UA_VLC)
            }
            2 -> {
                // Profile 2: Native Android HttpURLConnection + FFmpeg Lavf UA (TiviMate / Smarters style)
                nextNative = true
                nextUrl = currentUrl
                nextHeaders = mapOf("User-Agent" to UA_LAVF)
            }
            3 -> {
                // Profile 3: Native Android HttpURLConnection + original portal headers (Cookie / Referer / MAG UA)
                if (currentHeaders.isEmpty()) return tryNextFallbackProfile(httpCode)
                nextNative = true
                nextUrl = currentUrl
                nextHeaders = currentHeaders
            }
            4 -> {
                // Profile 4: OkHttp + Desktop Chrome UA (bypasses Cloudflare bot checks on VOD CDNs)
                nextNative = false
                nextUrl = currentUrl
                nextHeaders = mapOf("User-Agent" to UA_CHROME)
            }
            5 -> {
                // Profile 5: For Live TV .ts <-> .m3u8 swap (fixes Xtream/Stalker panels returning 405 on .ts)
                if (!st.isLive) return false
                val swapped = swapLiveExtension(currentUrl) ?: return false
                nextNative = true
                nextUrl = swapped
                nextHeaders = mapOf("User-Agent" to UA_VLC)
            }
            else -> return false
        }

        launchInternal(
            url = nextUrl,
            headers = nextHeaders,
            useNative = nextNative,
            isLive = st.isLive,
            externalSubtitleFile = currentSubtitleFile,
            externalSubtitleLang = currentSubtitleLang,
            startPositionMs = currentStartPosMs
        )
        return true
    }

    private fun swapLiveExtension(url: String): String? {
        val qIdx = url.indexOf('?')
        val base = if (qIdx >= 0) url.substring(0, qIdx) else url
        val query = if (qIdx >= 0) url.substring(qIdx) else ""
        return when {
            base.endsWith(".ts", ignoreCase = true) -> base.dropLast(3) + ".m3u8" + query
            base.endsWith(".m3u8", ignoreCase = true) -> base.dropLast(5) + ".ts" + query
            else -> null
        }
    }

    private fun readSafeDurationMs(): Long {
        val raw = exoPlayer.duration
        return if (raw != C.TIME_UNSET && raw > 0L) raw else 0L
    }

    fun prepareLoading(title: String, subtitle: String, isLive: Boolean) {
        cancelStallWatchdog()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = ""
        retryStage = 0
        hasRenderedReadyForCurrent = false
        _progress.value = PlayerProgress(0L, 0L)
        _state.value = _state.value.copy(
            title = title,
            subtitle = subtitle,
            isLive = isLive,
            isPlaying = false,
            isBuffering = true,
            errorMessage = null,
            audioTracks = emptyList(),
            subtitleTracks = emptyList()
        )
    }

    fun showError(message: String) {
        cancelStallWatchdog()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = ""
        _state.value = _state.value.copy(
            isBuffering = false,
            isPlaying = false,
            errorMessage = message
        )
    }

    fun playStream(
        url: String,
        headers: Map<String, String>,
        title: String,
        subtitle: String,
        isLive: Boolean,
        externalSubtitleFile: File? = null,
        externalSubtitleLang: String = "he",
        startPositionMs: Long = 0L
    ) {
        val cleanUrl = url.trim()
        val lower = cleanUrl.lowercase()
        if (!(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("rtsp://") || lower.startsWith("file://"))) {
            showError("Invalid stream URL returned by server")
            return
        }

        currentUrl = cleanUrl
        currentHeaders = headers
        currentSubtitleFile = externalSubtitleFile
        currentSubtitleLang = externalSubtitleLang
        currentStartPosMs = startPositionMs
        retryStage = 0

        _progress.value = PlayerProgress(positionMs = startPositionMs, durationMs = 0L)
        _state.value = _state.value.copy(
            title = title,
            subtitle = subtitle,
            isLive = isLive,
            isBuffering = true,
            errorMessage = null
        )

        // Start cleanly with OkHttp + clean headers (or provided UA without X-User-Agent that triggers 403/405)
        val initialHeaders = HashMap<String, String>()
        val ua = headers["User-Agent"]?.takeIf { it.isNotBlank() } ?: UA_VLC
        initialHeaders["User-Agent"] = ua
        headers["Referer"]?.takeIf { it.isNotBlank() }?.let { initialHeaders["Referer"] = it }

        launchInternal(
            url = cleanUrl,
            headers = initialHeaders,
            useNative = false,
            isLive = isLive,
            externalSubtitleFile = externalSubtitleFile,
            externalSubtitleLang = externalSubtitleLang,
            startPositionMs = startPositionMs
        )
    }

    private fun launchInternal(
        url: String,
        headers: Map<String, String>,
        useNative: Boolean,
        isLive: Boolean,
        externalSubtitleFile: File?,
        externalSubtitleLang: String,
        startPositionMs: Long
    ) {
        useNativeHttp = useNative
        val cleanHeaders = HashMap<String, String>()
        headers.forEach { (k, v) -> if (v.isNotBlank()) cleanHeaders[k] = v }
        val ua = cleanHeaders["User-Agent"] ?: UA_VLC

        okHttpFactory.setUserAgent(ua)
        okHttpFactory.setDefaultRequestProperties(cleanHeaders)
        nativeHttpFactory.setUserAgent(ua)
        nativeHttpFactory.setDefaultRequestProperties(cleanHeaders)

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(url))
        if (isLive) {
            itemBuilder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(3_500L)
                    .setMinOffsetMs(1_500L)
                    .setMaxOffsetMs(10_000L)
                    .build()
            )
        }
        if (externalSubtitleFile != null && externalSubtitleFile.exists()) {
            val mime = if (externalSubtitleFile.name.endsWith(".vtt", true)) {
                MimeTypes.TEXT_VTT
            } else {
                MimeTypes.APPLICATION_SUBRIP
            }
            val subCfg = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(externalSubtitleFile))
                .setMimeType(mime)
                .setLanguage(externalSubtitleLang)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            itemBuilder.setSubtitleConfigurations(listOf(subCfg))
        }

        hasRenderedReadyForCurrent = false
        _state.value = _state.value.copy(isBuffering = true, errorMessage = null)
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.setMediaItem(itemBuilder.build(), startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        if (url.startsWith("http", ignoreCase = true)) {
            armStallWatchdog()
        }
    }

    fun playLocalFile(file: File, title: String, subtitle: String) {
        playStream(
            url = Uri.fromFile(file).toString(),
            headers = emptyMap(),
            title = title,
            subtitle = subtitle,
            isLive = false
        )
    }

    fun attachExternalSubtitle(file: File, language: String = "he") {
        if (currentUrl.isBlank()) return
        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val st = _state.value
        playStream(
            url = currentUrl,
            headers = currentHeaders,
            title = st.title,
            subtitle = st.subtitle,
            isLive = st.isLive,
            externalSubtitleFile = file,
            externalSubtitleLang = language,
            startPositionMs = if (st.isLive) 0L else resumePos
        )
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
    }

    fun seekBy(deltaMs: Long) {
        val dur = readSafeDurationMs()
        val cur = exoPlayer.currentPosition.coerceAtLeast(0L)
        val target = if (dur > 0L) (cur + deltaMs).coerceIn(0L, dur) else (cur + deltaMs).coerceAtLeast(0L)
        exoPlayer.seekTo(target)
        pollProgress(force = true)
    }

    fun stop() {
        cancelStallWatchdog()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = ""
        retryStage = 0
        _progress.value = PlayerProgress(0L, 0L)
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false, errorMessage = null)
    }

    fun setResizeMode(mode: Int) {
        _state.value = _state.value.copy(resizeMode = mode)
    }

    fun selectAudioTrack(option: MediaTrackOption) {
        val groups = exoPlayer.currentTracks.groups
        val group = groups.getOrNull(option.groupIndex) ?: return
        val params = exoPlayer.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)))
            .build()
        exoPlayer.trackSelectionParameters = params
    }

    fun selectSubtitleTrack(option: MediaTrackOption?) {
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)))
        }
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun pollProgress(force: Boolean = false) {
        if (!force && (_state.value.isLive || !exoPlayer.isPlaying)) return
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = readSafeDurationMs()
        val cur = _progress.value
        if (pos != cur.positionMs || dur != cur.durationMs) {
            _progress.value = PlayerProgress(positionMs = pos, durationMs = dur)
        }
    }

    private fun refreshTracks(tracks: Tracks) {
        val audio = ArrayList<MediaTrackOption>()
        val subs = ArrayList<MediaTrackOption>()
        tracks.groups.forEachIndexed { gIdx, group ->
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val label = buildString {
                    if (!fmt.label.isNullOrBlank()) append(fmt.label)
                    else if (!fmt.language.isNullOrBlank()) append(fmt.language!!.uppercase())
                    else append("Track ${tIdx + 1}")
                    if (fmt.channelCount > 0) append(" (${fmt.channelCount}ch)")
                }
                val opt = MediaTrackOption(gIdx, tIdx, label, group.isTrackSelected(tIdx))
                when (group.type) {
                    C.TRACK_TYPE_AUDIO -> audio.add(opt)
                    C.TRACK_TYPE_TEXT -> subs.add(opt)
                }
            }
        }
        _state.value = _state.value.copy(audioTracks = audio, subtitleTracks = subs)
    }

    fun release() {
        cancelStallWatchdog()
        exoPlayer.release()
    }
}
