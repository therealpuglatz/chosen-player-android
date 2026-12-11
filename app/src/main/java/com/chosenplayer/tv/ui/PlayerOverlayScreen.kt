package com.chosenplayer.tv.ui

import android.graphics.Color as AndroidColor
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun ExoPlayerSurface(
    chosenPlayer: ChosenExoPlayer,
    resizeMode: Int,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                player = chosenPlayer.exoPlayer
                useController = false
                keepScreenOn = true
                subtitleView?.setStyle(
                    CaptionStyleCompat(
                        AndroidColor.WHITE,
                        AndroidColor.argb(170, 0, 0, 0),
                        AndroidColor.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        AndroidColor.BLACK,
                        null
                    )
                )
            }
        },
        update = { view ->
            if (view.player !== chosenPlayer.exoPlayer) view.player = chosenPlayer.exoPlayer
            view.resizeMode = resizeMode
        },
        modifier = modifier
    )
}

@Composable
fun FullscreenPlayerScreen(
    chosenPlayer: ChosenExoPlayer,
    lang: String,
    onExitFullscreen: () -> Unit,
    onZapChannel: (Int) -> Unit,
    onOpenSubtitles: () -> Unit
) {
    val pState by chosenPlayer.state.collectAsState()
    var showOsd by remember { mutableStateOf(true) }
    var osdNonce by remember { mutableIntStateOf(0) }
    var showTracksDialog by remember { mutableStateOf(false) }
    val rootFocus = remember { FocusRequester() }

    LaunchedEffect(osdNonce, showOsd, showTracksDialog) {
        if (showOsd && !showTracksDialog) {
            delay(5500)
            showOsd = false
        }
    }

    LaunchedEffect(Unit) {
        runCatching { rootFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        if (showTracksDialog) {
                            showTracksDialog = false
                            true
                        } else if (showOsd) {
                            showOsd = false
                            true
                        } else {
                            onExitFullscreen()
                            true
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                        if (!showOsd && pState.isLive) {
                            onZapChannel(-1)
                            showOsd = true; osdNonce++
                            true
                        } else {
                            showOsd = true; osdNonce++
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        if (!showOsd && pState.isLive) {
                            onZapChannel(1)
                            showOsd = true; osdNonce++
                            true
                        } else {
                            showOsd = true; osdNonce++
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!showOsd && !pState.isLive) {
                            chosenPlayer.seekBy(15_000L)
                            showOsd = true; osdNonce++
                            true
                        } else {
                            showOsd = true; osdNonce++
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!showOsd && !pState.isLive) {
                            chosenPlayer.seekBy(-15_000L)
                            showOsd = true; osdNonce++
                            true
                        } else {
                            showOsd = true; osdNonce++
                            false
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        chosenPlayer.togglePlayPause()
                        showOsd = true; osdNonce++
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (!showOsd) {
                            showOsd = true; osdNonce++
                            true
                        } else {
                            osdNonce++
                            false
                        }
                    }
                    else -> {
                        osdNonce++
                        false
                    }
                }
            }
    ) {
        ExoPlayerSurface(
            chosenPlayer = chosenPlayer,
            resizeMode = pState.resizeMode,
            modifier = Modifier.fillMaxSize()
        )

        if (pState.isBuffering) {
            CircularProgressIndicator(
                color = RoyalGold,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(54.dp)
            )
        }

        if (!pState.errorMessage.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(NavyPanel.copy(alpha = 0.92f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                Text(
                    text = pState.errorMessage ?: "",
                    color = Color(0xFFFCA5A5),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (showOsd) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, NavyDeep.copy(alpha = 0.92f), NavyDeep)
                        )
                    )
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pState.title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (pState.subtitle.isNotBlank()) {
                            Text(
                                text = pState.subtitle,
                                color = RoyalGoldLight,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (pState.isLive) {
                        Text(
                            text = "● LIVE",
                            color = Color(0xFFF87171),
                            fontWeight = FontWeight.Black,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .background(DangerRed.copy(alpha = 0.2f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }

                if (!pState.isLive && pState.durationMs > 0L) {
                    val frac = (pState.positionMs.toFloat() / pState.durationMs.toFloat()).coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { frac },
                            color = RoyalGold,
                            trackColor = NavyBorder,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(formatDurationMs(pState.positionMs), color = TextPrimary, fontSize = 12.sp)
                            Text(formatDurationMs(pState.durationMs), color = TextMuted, fontSize = 12.sp)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TvActionButton(
                        text = Loc.t("Back", lang),
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        accentColor = NavySurface,
                        onClick = onExitFullscreen
                    )
                    TvActionButton(
                        text = if (pState.isPlaying) "⏸" else "▶",
                        accentColor = TurqAccent,
                        onClick = { chosenPlayer.togglePlayPause(); osdNonce++ }
                    )
                    if (pState.isLive) {
                        TvActionButton(
                            text = "▲ CH-",
                            accentColor = NavySurface,
                            onClick = { onZapChannel(-1); osdNonce++ }
                        )
                        TvActionButton(
                            text = "▼ CH+",
                            accentColor = NavySurface,
                            onClick = { onZapChannel(1); osdNonce++ }
                        )
                    } else {
                        TvActionButton(
                            text = "-30s",
                            accentColor = NavySurface,
                            onClick = { chosenPlayer.seekBy(-30_000L); osdNonce++ }
                        )
                        TvActionButton(
                            text = "+30s",
                            accentColor = NavySurface,
                            onClick = { chosenPlayer.seekBy(30_000L); osdNonce++ }
                        )
                    }
                    TvActionButton(
                        text = Loc.t("Subtitles", lang),
                        icon = Icons.Default.Subtitles,
                        accentColor = NavySurface,
                        onClick = { onOpenSubtitles(); osdNonce++ }
                    )
                    TvActionButton(
                        text = Loc.t("Audio & Video", lang),
                        icon = Icons.Default.Tune,
                        accentColor = NavySurface,
                        onClick = { showTracksDialog = true }
                    )
                }
            }
        }

        if (showTracksDialog) {
            TracksSelectionDialog(
                chosenPlayer = chosenPlayer,
                lang = lang,
                onDismiss = { showTracksDialog = false }
            )
        }
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
