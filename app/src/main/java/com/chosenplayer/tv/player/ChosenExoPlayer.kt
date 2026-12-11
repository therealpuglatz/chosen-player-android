package com.chosenplayer.tv.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

data class PlayerUiState(
    val title: String = "",
    val subtitle: String = "",
    val isLive: Boolean = true,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    val audioTracks: List<MediaTrackOption> = emptyList(),
    val subtitleTracks: List<MediaTrackOption> = emptyList()
)

@OptIn(UnstableApi::class)
class ChosenExoPlayer(private val context: Context) {
    // Dedicated HTTP/1.1 client for video streaming so EPG/IMDb calls never starve playback
    private val streamHttpClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val httpFactory = OkHttpDataSource.Factory(streamHttpClient)
        .setUserAgent("ChosenPlayer/1.2 (AndroidTV)")

    private val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

    private val extractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)

    // Enable decoder fallback so Android TV boxes gracefully handle MKV / High-profile H264 / HEVC / AC3
    private val renderersFactory = DefaultRenderersFactory(context)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        .setEnableDecoderFallback(true)

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(12_000, 40_000, 1_500, 3_000)
                .build()
        )
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state

    private var currentUrl: String = ""
    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentSubtitleFile: File? = null
    private var currentSubtitleLang: String = "he"

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = readSafeDurationMs()
                _state.value = _state.value.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    isPlaying = exoPlayer.isPlaying,
                    durationMs = dur
                )
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val dur = readSafeDurationMs()
                if (dur > 0L && dur != _state.value.durationMs) {
                    _state.value = _state.value.copy(durationMs = dur)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPlaying = isPlaying, durationMs = readSafeDurationMs())
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTracks(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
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

    private fun readSafeDurationMs(): Long {
        val raw = exoPlayer.duration
        return if (raw != C.TIME_UNSET && raw > 0L) raw else 0L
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
            _state.value = _state.value.copy(
                title = title,
                subtitle = subtitle,
                isLive = isLive,
                isBuffering = false,
                isPlaying = false,
                errorMessage = "Invalid stream URL returned by server"
            )
            return
        }

        currentUrl = cleanUrl
        currentHeaders = headers
        currentSubtitleFile = externalSubtitleFile
        currentSubtitleLang = externalSubtitleLang

        val reqHeaders = HashMap<String, String>()
        headers.forEach { (k, v) -> if (v.isNotBlank()) reqHeaders[k] = v }
        if (!reqHeaders.containsKey("User-Agent")) {
            reqHeaders["User-Agent"] = "ChosenPlayer/1.2 (AndroidTV)"
        }
        reqHeaders["Accept"] = "*/*"
        httpFactory.setDefaultRequestProperties(reqHeaders)

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(cleanUrl))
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

        _state.value = _state.value.copy(
            title = title,
            subtitle = subtitle,
            isLive = isLive,
            isBuffering = true,
            errorMessage = null,
            positionMs = startPositionMs,
            durationMs = 0L
        )

        exoPlayer.stop()
        exoPlayer.setMediaItem(itemBuilder.build(), startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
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
        pollProgress()
    }

    fun seekToFraction(fraction: Float) {
        val dur = readSafeDurationMs()
        if (dur <= 0L) return
        val target = (dur * fraction.coerceIn(0f, 1f)).toLong()
        exoPlayer.seekTo(target)
        pollProgress()
    }

    fun stop() {
        exoPlayer.stop()
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false)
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

    fun pollProgress() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = readSafeDurationMs()
        if (pos != _state.value.positionMs || dur != _state.value.durationMs) {
            _state.value = _state.value.copy(positionMs = pos, durationMs = dur)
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
        exoPlayer.release()
    }
}
