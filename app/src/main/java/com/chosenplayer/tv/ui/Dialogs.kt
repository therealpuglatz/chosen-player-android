package com.chosenplayer.tv.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
@Composable
fun TracksSelectionDialog(
    chosenPlayer: ChosenExoPlayer,
    lang: String,
    onDismiss: () -> Unit
) {
    val pState by chosenPlayer.state.collectAsState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 560.dp)
                .heightIn(max = 520.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = Loc.t("Audio & Video", lang),
                    color = RoyalGoldLight,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                TvActionButton(
                    text = Loc.t("Close", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(Loc.t("Aspect Ratio", lang), color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val modes = listOf(
                        AspectRatioFrameLayout.RESIZE_MODE_FIT to Loc.t("Fit", lang),
                        AspectRatioFrameLayout.RESIZE_MODE_FILL to Loc.t("Stretch", lang),
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to Loc.t("Zoom", lang)
                    )
                    modes.forEach { (mode, label) ->
                        TvActionButton(
                            text = label,
                            accentColor = if (pState.resizeMode == mode) TurqAccent else NavySurface,
                            onClick = { chosenPlayer.setResizeMode(mode) }
                        )
                    }
                }

                Text(Loc.t("Audio Track", lang), color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (pState.audioTracks.isEmpty()) {
                    Text("—", color = TextMuted, fontSize = 13.sp)
                } else {
                    pState.audioTracks.forEach { tr ->
                        TvFocusCard(
                            onClick = { chosenPlayer.selectAudioTrack(tr) },
                            selected = tr.selected,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = (if (tr.selected) "✓ " else "") + tr.label,
                                fontSize = 13.sp,
                                fontWeight = if (tr.selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                            )
                        }
                    }
                }

                Text(Loc.t("Subtitle Track", lang), color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                TvFocusCard(
                    onClick = { chosenPlayer.selectSubtitleTrack(null) },
                    selected = pState.subtitleTracks.none { it.selected },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = Loc.t("No Subtitles", lang),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
                pState.subtitleTracks.forEach { tr ->
                    TvFocusCard(
                        onClick = { chosenPlayer.selectSubtitleTrack(tr) },
                        selected = tr.selected,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = (if (tr.selected) "✓ " else "") + tr.label,
                            fontSize = 13.sp,
                            fontWeight = if (tr.selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ServerEditorDialog(
    existing: ServerProfile?,
    lang: String,
    onDismiss: () -> Unit,
    onSave: (
        existingId: String?,
        name: String,
        type: SourceType,
        url: String,
        username: String,
        passwordPlain: String,
        macPlain: String,
        customEpgUrl: String
    ) -> Unit
) {
    var name by remember(existing) { mutableStateOf(existing?.name ?: "") }
    var type by remember(existing) { mutableStateOf(existing?.type ?: SourceType.XTREAM) }
    var url by remember(existing) { mutableStateOf(existing?.url ?: "") }
    var username by remember(existing) { mutableStateOf(existing?.username ?: "") }
    var password by remember(existing) {
        mutableStateOf(if (existing != null) SecretStore.unprotect(existing.protectedPassword) else "")
    }
    var mac by remember(existing) {
        mutableStateOf(if (existing != null) SecretStore.unprotect(existing.protectedMac) else "00:1A:79:")
    }
    var customEpg by remember(existing) { mutableStateOf(existing?.customEpgUrl ?: "") }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = RoyalGold,
        unfocusedBorderColor = NavyBorder,
        focusedTextColor = Color.White,
        unfocusedTextColor = TextPrimary,
        focusedLabelColor = RoyalGoldLight,
        unfocusedLabelColor = TextMuted,
        cursorColor = RoyalGold
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 360.dp, max = 600.dp)
                .heightIn(max = 620.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (existing == null) Loc.t("Add Server", lang) else Loc.t("Edit Server", lang),
                color = RoyalGoldLight,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold
            )

            // Server Type selector (TV remote friendly)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    SourceType.XTREAM to "Xtream Codes",
                    SourceType.STALKER to "Stalker / MAG",
                    SourceType.M3U to "M3U URL"
                ).forEach { (st, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (type == st) TurqAccent else NavySurface,
                        onClick = { type = st }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(Loc.t("Server Name", lang)) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(Loc.t("Portal / Server URL", lang)) },
                    placeholder = {
                        Text(
                            when (type) {
                                SourceType.STALKER -> "http://portal.example.com:8080/c/"
                                SourceType.XTREAM -> "http://server.example.com:8080"
                                SourceType.M3U -> "http://example.com/playlist.m3u"
                            },
                            color = TextMuted
                        )
                    },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (type == SourceType.XTREAM) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text(Loc.t("Username", lang)) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(Loc.t("Password", lang)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (type == SourceType.STALKER) {
                    OutlinedTextField(
                        value = mac,
                        onValueChange = { mac = it },
                        label = { Text(Loc.t("MAC Address", lang)) },
                        placeholder = { Text("00:1A:79:XX:XX:XX", color = TextMuted) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = customEpg,
                    onValueChange = { customEpg = it },
                    label = { Text(Loc.t("Custom EPG URL (Optional)", lang)) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                TvActionButton(
                    text = Loc.t("Cancel", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
                TvActionButton(
                    text = Loc.t("Save", lang),
                    accentColor = RoyalGold,
                    contentColor = NavyMain,
                    enabled = url.trim().startsWith("http", ignoreCase = true),
                    onClick = {
                        onSave(existing?.id, name, type, url, username, password, mac, customEpg)
                    }
                )
            }
        }
    }
}

@Composable
fun SubtitlesSearchDialog(
    loading: Boolean,
    results: List<SubtitleItem>,
    message: String,
    lang: String,
    onSelect: (SubtitleItem) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 360.dp, max = 640.dp)
                .heightIn(min = 260.dp, max = 540.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, TurqBright.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null, tint = TurqBright)
                    Text(
                        text = Loc.t("Subtitles", lang),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                TvActionButton(
                    text = Loc.t("Close", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            if (message.isNotBlank()) {
                Text(message, color = RoyalGoldLight, fontSize = 13.sp)
            }

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold)
                        Text(Loc.t("Searching subtitles...", lang), color = TextMuted, fontSize = 13.sp)
                    }
                }
            } else if (results.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(Loc.t("No subtitles found", lang), color = TextMuted, fontSize = 14.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(results, key = { it.id }) { sub ->
                        TvFocusCard(
                            onClick = { onSelect(sub) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = sub.title,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${sub.source} · ${sub.language.uppercase(Locale.ROOT)}",
                                        fontSize = 12.sp,
                                        color = TurqBright
                                    )
                                }
                                Text(
                                    text = if (sub.language.equals("he", true)) "🇮🇱 HE" else sub.language.uppercase(Locale.ROOT),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = RoyalGold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CatchupArchiveDialog(
    channel: ChannelItem?,
    programs: List<EpgProgram>,
    lang: String,
    onPlayProgram: (ChannelItem, EpgProgram) -> Unit,
    onDismiss: () -> Unit
) {
    if (channel == null) return
    val timeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 360.dp, max = 660.dp)
                .heightIn(min = 260.dp, max = 560.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(1.5.dp, RoyalGold.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "↺ ${Loc.t("Catchup Archive", lang)}",
                        color = RoyalGoldLight,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(channel.name, color = TextMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TvActionButton(
                    text = Loc.t("Close", lang),
                    accentColor = NavySurface,
                    onClick = onDismiss
                )
            }

            if (programs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(Loc.t("No archive programs", lang), color = TextMuted, fontSize = 14.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(programs) { prog ->
                        TvFocusCard(
                            onClick = { onPlayProgram(channel, prog) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = prog.title,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = timeFmt.format(Date(prog.startUtcMs)),
                                        fontSize = 12.sp,
                                        color = RoyalGold
                                    )
                                }
                                if (prog.description.isNotBlank()) {
                                    Text(
                                        text = prog.description,
                                        fontSize = 12.sp,
                                        color = TextMuted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
