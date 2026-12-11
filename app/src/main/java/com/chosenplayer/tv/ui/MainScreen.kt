package com.chosenplayer.tv.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chosenplayer.tv.AppUiState
import com.chosenplayer.tv.AppViewModel
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.MainSection
import com.chosenplayer.tv.R
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.components.TvNavRailButton
import com.chosenplayer.tv.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChosenPlayerAppRoot(vm: AppViewModel) {
    val state by vm.ui.collectAsState()
    val lang = state.language

    if (state.isFullscreen) {
        FullscreenPlayerScreen(
            chosenPlayer = vm.player,
            lang = lang,
            onExitFullscreen = { vm.setFullscreen(false) },
            onZapChannel = { vm.zapChannel(it) },
            onOpenSubtitles = { vm.openSubtitlesSearch() }
        )
    } else {
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val isCompactPhone = screenWidthDp < 720

        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(NavyMain)
        ) {
            // Left Royal Navigation Sidebar (10-Foot TV D-Pad Friendly)
            NavigationSidebar(
                state = state,
                compact = isCompactPhone,
                onSelectSection = { vm.setSection(it) }
            )

            // Main Workspace
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TopHeaderStrip(state = state, onToggleLanguage = {
                    vm.setLanguage(if (state.language == "he") "en" else "he")
                })

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (state.section) {
                        MainSection.LIVE_TV -> LiveTvWorkspace(vm = vm, state = state, isCompact = isCompactPhone)
                        MainSection.LIVE_SPORTS -> LiveSportsWorkspace(vm = vm, state = state)
                        MainSection.VOD -> VodWorkspace(vm = vm, state = state)
                        MainSection.SERIES -> SeriesWorkspace(vm = vm, state = state)
                        MainSection.FAVORITES -> FavoritesWorkspace(vm = vm, state = state)
                        MainSection.SERVERS -> ServersWorkspace(vm = vm, state = state)
                        MainSection.SETTINGS -> SettingsWorkspace(vm = vm, state = state)
                    }
                }
            }
        }
    }

    if (state.showServerDialog) {
        ServerEditorDialog(
            existing = state.editingServer,
            lang = lang,
            onDismiss = { vm.closeServerDialog() },
            onSave = { id, name, type, url, user, pass, mac, epg ->
                vm.saveServer(id, name, type, url, user, pass, mac, epg)
            }
        )
    }

    if (state.showSubtitlesDialog) {
        SubtitlesSearchDialog(
            loading = state.subtitlesLoading,
            results = state.subtitleResults,
            message = state.subtitleMessage,
            lang = lang,
            onSelect = { vm.loadSubtitle(it) },
            onDismiss = { vm.closeSubtitlesDialog() }
        )
    }

    if (state.showCatchupDialog) {
        CatchupArchiveDialog(
            channel = state.catchupChannel,
            programs = state.catchupPrograms,
            lang = lang,
            onPlayProgram = { ch, prog -> vm.playCatchupProgram(ch, prog) },
            onDismiss = { vm.closeCatchupDialog() }
        )
    }
}

@Composable
private fun NavigationSidebar(
    state: AppUiState,
    compact: Boolean,
    onSelectSection: (MainSection) -> Unit
) {
    val lang = state.language
    val onlineCount = state.servers.count { it.connected }
    val updateBadge = if (state.updateInfo?.hasUpdate == true) "NEW" else null

    Column(
        modifier = Modifier
            .width(if (compact) 150.dp else 218.dp)
            .fillMaxHeight()
            .background(NavyDeep)
            .border(1.dp, NavyBorder.copy(alpha = 0.5f))
            .padding(horizontal = 10.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Brand Logo Header (Crowned Shield #2)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.chosen_logo),
                contentDescription = "Chosen Player",
                modifier = Modifier.size(40.dp)
            )
            Column {
                Text(
                    text = "CHOSEN",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "THE CORONATION",
                    color = RoyalGold,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        TvNavRailButton(
            label = Loc.t("Live TV", lang),
            icon = Icons.Default.LiveTv,
            selected = state.section == MainSection.LIVE_TV,
            onClick = { onSelectSection(MainSection.LIVE_TV) }
        )
        TvNavRailButton(
            label = Loc.t("Live Sports", lang),
            icon = Icons.Default.SportsSoccer,
            selected = state.section == MainSection.LIVE_SPORTS,
            onClick = { onSelectSection(MainSection.LIVE_SPORTS) }
        )
        TvNavRailButton(
            label = Loc.t("VOD", lang),
            icon = Icons.Default.Movie,
            selected = state.section == MainSection.VOD,
            onClick = { onSelectSection(MainSection.VOD) }
        )
        TvNavRailButton(
            label = Loc.t("Series", lang),
            icon = Icons.Default.Tv,
            selected = state.section == MainSection.SERIES,
            onClick = { onSelectSection(MainSection.SERIES) }
        )
        TvNavRailButton(
            label = Loc.t("Favorites", lang),
            icon = Icons.Default.Star,
            selected = state.section == MainSection.FAVORITES,
            badge = state.favorites.size.takeIf { it > 0 }?.toString(),
            onClick = { onSelectSection(MainSection.FAVORITES) }
        )
        TvNavRailButton(
            label = Loc.t("Servers", lang),
            icon = Icons.Default.Dns,
            selected = state.section == MainSection.SERVERS,
            badge = "$onlineCount/${state.servers.size}",
            onClick = { onSelectSection(MainSection.SERVERS) }
        )

        Spacer(modifier = Modifier.weight(1f))

        TvNavRailButton(
            label = Loc.t("Settings", lang),
            icon = Icons.Default.Settings,
            selected = state.section == MainSection.SETTINGS,
            badge = updateBadge,
            onClick = { onSelectSection(MainSection.SETTINGS) }
        )

        Text(
            text = "Android TV · v${BuildConfig.VERSION_NAME}",
            color = TextMuted.copy(alpha = 0.7f),
            fontSize = 10.sp,
            modifier = Modifier.padding(start = 10.dp, top = 4.dp)
        )
    }
}

@Composable
private fun TopHeaderStrip(
    state: AppUiState,
    onToggleLanguage: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(12.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = state.epgStatus,
                color = TurqBright,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.statusBanner.isNotBlank()) {
                Text(
                    text = "·  ${state.statusBanner}",
                    color = TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        TvActionButton(
            text = if (state.language == "he") "🌐 עברית" else "🌐 English",
            accentColor = NavySurface,
            onClick = onToggleLanguage
        )
    }
}

// ==================== 1. LIVE TV WORKSPACE ====================

@Composable
private fun LiveTvWorkspace(vm: AppViewModel, state: AppUiState, isCompact: Boolean) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    if (connectedServers.isEmpty()) {
        EmptyStatePrompt(
            message = if (state.servers.isEmpty()) Loc.t("No servers configured", lang) else Loc.t("Connect a server first", lang),
            buttonText = Loc.t("Servers", lang),
            onClick = { vm.setSection(MainSection.SERVERS) }
        )
        return
    }

    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.first()
    val channels = remember(state.activeServerId, state.selectedCategoryId, state.liveSearchQuery, activeServer.liveChannels) {
        vm.getDisplayedLiveChannels()
    }
    val pState by vm.player.state.collectAsState()
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Server Switcher + Global Live Channel Search Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(connectedServers, key = { it.profile.id }) { srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = state.liveSearchQuery,
                onValueChange = { vm.setLiveSearch(it) },
                placeholder = { Text(Loc.t("Search channels...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TurqBright) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = RoyalGold
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )

            if (state.liveSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.setLiveSearch("") }
                )
            }
        }

        // Main 3-Pane TV Layout: Categories | Channels + EPG | Preview Player + Details
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Categories Pane
            if (!isCompact) {
                LazyColumn(
                    modifier = Modifier
                        .width(200.dp)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item {
                        TvFocusCard(
                            onClick = { vm.selectCategory("*") },
                            selected = state.selectedCategoryId == "*",
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "${Loc.t("All Categories", lang)} (${activeServer.liveChannels.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                    items(activeServer.liveCategories, key = { it.id }) { cat ->
                        TvFocusCard(
                            onClick = { vm.selectCategory(cat.id) },
                            selected = state.selectedCategoryId == cat.id,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = cat.name,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

            // Channels + Live EPG List
            Column(
                modifier = Modifier
                    .weight(1.15f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${channels.size} ${Loc.t("Channels", lang)}",
                        color = RoyalGoldLight,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (state.liveSearchQuery.isNotBlank()) {
                        Text(
                            text = Loc.t("Searching all categories", lang),
                            color = TurqBright,
                            fontSize = 11.sp
                        )
                    }
                }

                if (channels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(Loc.t("No channels found", lang), color = TextMuted)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(channels, key = { it.uniqueKey }) { ch ->
                            val isSelected = state.selectedChannel?.uniqueKey == ch.uniqueKey
                            val isFav = ch.uniqueKey in state.favorites
                            val epg = vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                            val nowCheck = System.currentTimeMillis() - epg.effectiveOffset(activeServer.profile.epgOffsetMinutes) * 60_000L
                            val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }

                            TvFocusCard(
                                onClick = {
                                    if (isSelected) vm.playChannel(ch, goFullscreen = true)
                                    else {
                                        vm.selectChannel(ch)
                                        vm.playChannel(ch, goFullscreen = isCompact)
                                    }
                                },
                                selected = isSelected,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (ch.logoUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = ch.logoUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(NavyDeep)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = ch.name,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (ch.hasArchive) {
                                                Text("↺", color = TurqBright, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                            if (isFav) {
                                                Text("★", color = RoyalGold, fontSize = 13.sp)
                                            }
                                        }
                                        if (nowProg != null) {
                                            Text(
                                                text = "${timeFmt.format(Date(nowProg.startUtcMs))}  ${nowProg.title}",
                                                color = TurqBright,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            LinearProgressIndicator(
                                                progress = { nowProg.progressAt(nowCheck) },
                                                color = RoyalGold,
                                                trackColor = NavyBorder,
                                                modifier = Modifier.fillMaxWidth().height(3.dp)
                                            )
                                        } else {
                                            Text(
                                                text = ch.categoryName.ifBlank { Loc.t("No guide data", lang) },
                                                color = TextMuted,
                                                fontSize = 11.sp,
                                                maxLines = 1,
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

            // Right Live Preview & EPG Details Pane (shown on TV & Tablets)
            if (!isCompact) {
                val sel = state.selectedChannel ?: channels.firstOrNull()
                val selEpg = sel?.let { vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, it) }
                val checkMs = System.currentTimeMillis() - (selEpg?.effectiveOffset(activeServer.profile.epgOffsetMinutes) ?: 0) * 60_000L
                val curProg = selEpg?.programs?.firstOrNull { it.isLiveAt(checkMs) }
                val nextProg = selEpg?.programs?.firstOrNull { it.startUtcMs > checkMs }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Mini Live ExoPlayer Preview Box
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black)
                            .border(1.dp, RoyalGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    ) {
                        ExoPlayerSurface(
                            chosenPlayer = vm.player,
                            resizeMode = pState.resizeMode,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (pState.isBuffering) {
                            CircularProgressIndicator(
                                color = RoyalGold,
                                modifier = Modifier.align(Alignment.Center).size(32.dp)
                            )
                        }
                    }

                    if (sel != null) {
                        Text(
                            text = sel.name,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        // Quick TV Action Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TvActionButton(
                                text = Loc.t("Watch Fullscreen", lang),
                                icon = Icons.Default.Fullscreen,
                                accentColor = RoyalGold,
                                contentColor = NavyMain,
                                onClick = { vm.playChannel(sel, goFullscreen = true) }
                            )
                            TvActionButton(
                                text = if (sel.uniqueKey in state.favorites) "★" else "☆",
                                accentColor = NavySurface,
                                onClick = { vm.toggleFavorite(sel) }
                            )
                            if (sel.hasArchive) {
                                TvActionButton(
                                    text = "↺",
                                    accentColor = NavySurface,
                                    onClick = { vm.openCatchupForChannel(sel) }
                                )
                            }
                        }

                        // Now & Next EPG Card
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .background(NavySurface, RoundedCornerShape(10.dp))
                                .padding(12.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (curProg != null) {
                                Text(
                                    text = "● ${Loc.t("Now Airing", lang)} (${timeFmt.format(Date(curProg.startUtcMs))}–${timeFmt.format(Date(curProg.endUtcMs))})",
                                    color = TurqBright,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(curProg.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                if (curProg.description.isNotBlank()) {
                                    Text(curProg.description, color = TextMuted, fontSize = 12.sp)
                                }
                            } else {
                                Text(Loc.t("No guide data", lang), color = TextMuted, fontSize = 13.sp)
                            }
                            if (nextProg != null) {
                                HorizontalDivider(color = NavyBorder)
                                Text(
                                    text = "${Loc.t("Up Next", lang)} · ${timeFmt.format(Date(nextProg.startUtcMs))}",
                                    color = RoyalGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(nextProg.title, color = TextPrimary, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 2. LIVE SPORTS WORKSPACE ====================

@Composable
private fun LiveSportsWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    val filtered = remember(state.sportsRows, state.sportsQuery, state.sportsOnlyWithEpg) {
        val q = state.sportsQuery.trim().lowercase(Locale.ROOT)
        state.sportsRows.filter { row ->
            if (state.sportsOnlyWithEpg && row.current == null) return@filter false
            if (q.isEmpty()) return@filter true
            row.channel.name.lowercase(Locale.ROOT).contains(q) ||
                (row.current?.title?.lowercase(Locale.ROOT)?.contains(q) == true) ||
                (row.next?.title?.lowercase(Locale.ROOT)?.contains(q) == true)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = state.sportsQuery,
                onValueChange = { vm.setSportsQuery(it) },
                placeholder = { Text(Loc.t("Search sports...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.SportsSoccer, contentDescription = null, tint = SportsOrange) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )
            TvActionButton(
                text = if (state.sportsOnlyWithEpg) Loc.t("Only with active EPG", lang) else Loc.t("All Sports", lang),
                accentColor = if (state.sportsOnlyWithEpg) SportsOrange else NavySurface,
                onClick = { vm.setSportsOnlyWithEpg(!state.sportsOnlyWithEpg) }
            )
            TvActionButton(
                text = Loc.t("Refresh", lang),
                icon = Icons.Default.Refresh,
                accentColor = NavySurface,
                onClick = { vm.refreshSportsGuide() }
            )
        }

        if (state.sportsLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RoyalGold)
            }
        } else if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No channels found", lang), color = TextMuted)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.channel.uniqueKey }) { row ->
                    TvFocusCard(
                        onClick = { vm.playChannel(row.channel, goFullscreen = true) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = row.channel.countryHint.ifBlank { "⚽" },
                                color = SportsOrange,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp,
                                modifier = Modifier.width(34.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(row.channel.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(row.serverName, color = TextMuted, fontSize = 11.sp)
                            }
                            Column(modifier = Modifier.weight(1.6f)) {
                                if (row.current != null) {
                                    Text(
                                        text = "● ${row.current.title}",
                                        color = TurqBright,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${timeFmt.format(Date(row.current.startUtcMs))} – ${timeFmt.format(Date(row.current.endUtcMs))}",
                                        color = RoyalGoldLight,
                                        fontSize = 11.sp
                                    )
                                } else {
                                    Text(Loc.t("No guide data", lang), color = TextMuted, fontSize = 12.sp)
                                }
                            }
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = RoyalGold)
                        }
                    }
                }
            }
        }
    }
}

// ==================== 3. VOD (MOVIES) + IMDB WORKSPACE ====================

@Composable
private fun VodWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val activeServer = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    var searchInput by remember { mutableStateOf(state.vodSearchQuery) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                placeholder = { Text(Loc.t("Search movies...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RoyalGold) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )
            TvActionButton(
                text = Loc.t("Search", lang),
                accentColor = RoyalGold,
                contentColor = NavyMain,
                onClick = { vm.loadVod(state.vodCategoryId, searchInput) }
            )
        }

        // VOD Category Strip
        if (activeServer.vodCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    TvActionButton(
                        text = Loc.t("All Categories", lang),
                        accentColor = if (state.vodCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { searchInput = ""; vm.loadVod("*", "") }
                    )
                }
                items(activeServer.vodCategories, key = { it.id }) { cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.vodCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { searchInput = ""; vm.loadVod(cat.id, "") }
                    )
                }
            }
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(modifier = Modifier.weight(1.4f).fillMaxHeight()) {
                if (state.vodLoading) {
                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.align(Alignment.Center))
                } else if (state.vodItems.isEmpty()) {
                    Text(Loc.t("No channels found", lang), color = TextMuted, modifier = Modifier.align(Alignment.Center))
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.vodItems, key = { it.uniqueKey }) { movie ->
                            val selected = state.selectedVod?.uniqueKey == movie.uniqueKey
                            TvFocusCard(
                                onClick = {
                                    if (selected) vm.playVod(movie) else vm.selectVod(movie)
                                },
                                selected = selected,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    AsyncImage(
                                        model = movie.posterUrl,
                                        contentDescription = movie.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(175.dp)
                                            .background(NavyDeep)
                                    )
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text(
                                            text = movie.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (movie.rating.isNotBlank()) {
                                            Text("★ ${movie.rating}", color = RoyalGold, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Right IMDb Detail Panel
            val selVod = state.selectedVod
            if (selVod != null) {
                ImdbDetailPane(
                    title = state.selectedImdb?.title?.ifBlank { selVod.name } ?: selVod.name,
                    posterUrl = state.selectedImdb?.posterUrl?.ifBlank { selVod.posterUrl } ?: selVod.posterUrl,
                    year = state.selectedImdb?.year?.ifBlank { selVod.year } ?: selVod.year,
                    rating = state.selectedImdb?.rating?.ifBlank { selVod.rating } ?: selVod.rating,
                    genres = state.selectedImdb?.genres ?: selVod.categoryName,
                    cast = state.selectedImdb?.cast ?: "",
                    plot = state.selectedImdb?.plot?.ifBlank { selVod.description } ?: selVod.description,
                    loading = state.imdbLoading,
                    lang = lang,
                    onPlay = { vm.playVod(selVod) },
                    onSubtitles = { vm.openSubtitlesSearch() },
                    modifier = Modifier.weight(0.95f).fillMaxHeight()
                )
            }
        }
    }
}

// ==================== 4. SERIES + SEASONS/EPISODES + IMDB WORKSPACE ====================

@Composable
private fun SeriesWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val activeServer = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    var searchInput by remember { mutableStateOf(state.seriesSearchQuery) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                placeholder = { Text(Loc.t("Search series...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = RoyalGold) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )
            TvActionButton(
                text = Loc.t("Search", lang),
                accentColor = RoyalGold,
                contentColor = NavyMain,
                onClick = { vm.loadSeries(state.seriesCategoryId, searchInput) }
            )
        }

        if (activeServer.seriesCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    TvActionButton(
                        text = Loc.t("All Categories", lang),
                        accentColor = if (state.seriesCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { searchInput = ""; vm.loadSeries("*", "") }
                    )
                }
                items(activeServer.seriesCategories, key = { it.id }) { cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.seriesCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { searchInput = ""; vm.loadSeries(cat.id, "") }
                    )
                }
            }
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(modifier = Modifier.weight(1.25f).fillMaxHeight()) {
                if (state.seriesLoading) {
                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.align(Alignment.Center))
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.seriesItems, key = { it.uniqueKey }) { series ->
                            val selected = state.selectedSeries?.uniqueKey == series.uniqueKey
                            TvFocusCard(
                                onClick = { vm.selectSeries(series) },
                                selected = selected,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    AsyncImage(
                                        model = series.posterUrl,
                                        contentDescription = series.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(170.dp)
                                            .background(NavyDeep)
                                    )
                                    Text(
                                        text = series.name,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Right Series Detail + Seasons + Episodes
            val selSeries = state.selectedSeries
            if (selSeries != null) {
                Column(
                    modifier = Modifier
                        .weight(1.1f)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AsyncImage(
                            model = state.selectedImdb?.posterUrl?.ifBlank { selSeries.posterUrl } ?: selSeries.posterUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(84.dp)
                                .height(120.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(NavyDeep)
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = state.selectedImdb?.title?.ifBlank { selSeries.name } ?: selSeries.name,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val rating = state.selectedImdb?.rating?.ifBlank { selSeries.rating } ?: selSeries.rating
                            val year = state.selectedImdb?.year?.ifBlank { selSeries.year } ?: selSeries.year
                            Text(
                                text = listOfNotNull(
                                    year.takeIf { it.isNotBlank() },
                                    rating.takeIf { it.isNotBlank() }?.let { "★ $it IMDb" }
                                ).joinToString("  ·  "),
                                color = RoyalGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            val plot = state.selectedImdb?.plot?.ifBlank { selSeries.description } ?: selSeries.description
                            if (plot.isNotBlank()) {
                                Text(plot, color = TextMuted, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    // Seasons selector
                    if (state.seasons.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(state.seasons, key = { it.id }) { season ->
                                TvActionButton(
                                    text = season.name,
                                    accentColor = if (state.selectedSeason?.id == season.id) RoyalGold else NavySurface,
                                    contentColor = if (state.selectedSeason?.id == season.id) NavyMain else Color.White,
                                    onClick = { vm.selectSeason(season) }
                                )
                            }
                        }
                    }

                    // Episodes list
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(state.episodes, key = { it.id }) { ep ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TvFocusCard(
                                    onClick = { vm.playEpisode(selSeries, ep) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "E${ep.episodeNumber}",
                                            color = RoyalGold,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.sp
                                        )
                                        Text(
                                            text = ep.title,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright, modifier = Modifier.size(18.dp))
                                    }
                                }
                                TvActionButton(
                                    text = "💬",
                                    accentColor = NavySurface,
                                    onClick = { vm.openSubtitlesSearch(ep.seasonNumber, ep.episodeNumber) }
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
private fun ImdbDetailPane(
    title: String,
    posterUrl: String,
    year: String,
    rating: String,
    genres: String,
    cast: String,
    plot: String,
    loading: Boolean,
    lang: String,
    onPlay: () -> Unit,
    onSubtitles: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(NavyPanel, RoundedCornerShape(12.dp))
            .padding(14.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AsyncImage(
            model = posterUrl,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(NavyDeep)
        )
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
        if (loading) {
            LinearProgressIndicator(color = RoyalGold, trackColor = NavyBorder, modifier = Modifier.fillMaxWidth())
        }
        val metaLine = listOfNotNull(
            year.takeIf { it.isNotBlank() },
            rating.takeIf { it.isNotBlank() }?.let { "★ $it IMDb" },
            genres.takeIf { it.isNotBlank() }
        ).joinToString("  ·  ")
        if (metaLine.isNotBlank()) {
            Text(metaLine, color = RoyalGoldLight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        if (plot.isNotBlank()) {
            Text(plot, color = TextPrimary, fontSize = 13.sp, lineHeight = 19.sp)
        }
        if (cast.isNotBlank()) {
            Text("${Loc.t("Cast", lang)}: $cast", color = TextMuted, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvActionButton(
                text = Loc.t("Play", lang),
                icon = Icons.Default.PlayArrow,
                accentColor = RoyalGold,
                contentColor = NavyMain,
                onClick = onPlay
            )
            TvActionButton(
                text = Loc.t("Subtitles", lang),
                icon = Icons.Default.Subtitles,
                accentColor = TurqAccent,
                onClick = onSubtitles
            )
        }
    }
}

// ==================== 5. FAVORITES WORKSPACE ====================

@Composable
private fun FavoritesWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val favChannels = remember(state.favorites, state.servers) { vm.getFavoriteChannels() }

    if (favChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No favorites yet", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 230.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(favChannels, key = { it.uniqueKey }) { ch ->
            TvFocusCard(
                onClick = { vm.playChannel(ch, goFullscreen = true) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("★", color = RoyalGold, fontSize = 18.sp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ch.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(ch.categoryName, color = TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright)
                }
            }
        }
    }
}

// ==================== 6. SERVERS MANAGER WORKSPACE ====================

@Composable
private fun ServersWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t("Add Server", lang),
                icon = Icons.Default.Add,
                accentColor = RoyalGold,
                contentColor = NavyMain,
                onClick = { vm.openAddServer() }
            )
            if (state.servers.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Connect All", lang),
                    icon = Icons.Default.Link,
                    accentColor = TurqAccent,
                    onClick = { vm.connectAllServers() }
                )
            }
        }

        if (state.servers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No servers configured", lang), color = TextMuted, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.servers, key = { it.profile.id }) { st ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(
                                1.dp,
                                if (st.connected) TurqBright.copy(alpha = 0.55f) else NavyBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = st.profile.name,
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    text = "${st.profile.type.name}  ·  ${st.statusText}" +
                                        if (st.expiryText.isNotBlank()) "  ·  ${Loc.t("Expires", lang)}: ${st.expiryText}" else "",
                                    color = if (st.connected) TurqBright else TextMuted,
                                    fontSize = 12.sp
                                )
                            }
                            if (st.busy) {
                                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(22.dp))
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!st.connected) {
                                TvActionButton(
                                    text = Loc.t("Connect", lang),
                                    icon = Icons.Default.Link,
                                    accentColor = TurqAccent,
                                    enabled = !st.busy,
                                    onClick = { vm.connectServer(st.profile.id) }
                                )
                            } else {
                                TvActionButton(
                                    text = Loc.t("Disconnect", lang),
                                    icon = Icons.Default.LinkOff,
                                    accentColor = NavySurface,
                                    onClick = { vm.disconnectServer(st.profile.id) }
                                )
                            }
                            TvActionButton(
                                text = Loc.t("Edit", lang),
                                icon = Icons.Default.Edit,
                                accentColor = NavySurface,
                                onClick = { vm.openEditServer(st.profile) }
                            )
                            TvActionButton(
                                text = Loc.t("Delete", lang),
                                icon = Icons.Default.Delete,
                                accentColor = DangerRed.copy(alpha = 0.75f),
                                onClick = { vm.deleteServer(st.profile.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== 7. SETTINGS, EPG SYNC & APK AUTO-UPDATER ====================

@Composable
private fun SettingsWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Language Card
        SettingsCard(title = Loc.t("Language", lang)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = "עברית (RTL)",
                    icon = Icons.Default.Language,
                    accentColor = if (lang == "he") RoyalGold else NavySurface,
                    contentColor = if (lang == "he") NavyMain else Color.White,
                    onClick = { vm.setLanguage("he") }
                )
                TvActionButton(
                    text = "English (LTR)",
                    icon = Icons.Default.Language,
                    accentColor = if (lang == "en") RoyalGold else NavySurface,
                    contentColor = if (lang == "en") NavyMain else Color.White,
                    onClick = { vm.setLanguage("en") }
                )
            }
        }

        // EPG Sync Card
        SettingsCard(title = Loc.t("EPG Sync", lang)) {
            Text(state.epgStatus, color = TurqBright, fontSize = 13.sp)
            TvActionButton(
                text = Loc.t("Sync EPG Now", lang),
                icon = Icons.Default.Sync,
                accentColor = TurqAccent,
                onClick = { vm.syncEpg(force = true) }
            )
        }

        // In-App GitHub APK Auto-Updater Card
        SettingsCard(title = "${Loc.t("Check for Updates", lang)} · v${BuildConfig.VERSION_NAME}") {
            if (state.updateMessage.isNotBlank()) {
                Text(state.updateMessage, color = RoyalGoldLight, fontSize = 13.sp)
            }
            if (state.updateDownloadPct != null) {
                LinearProgressIndicator(
                    progress = { (state.updateDownloadPct / 100f).coerceIn(0f, 1f) },
                    color = RoyalGold,
                    trackColor = NavyBorder,
                    modifier = Modifier.fillMaxWidth().height(8.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = if (state.updateChecking) Loc.t("Checking for updates...", lang) else Loc.t("Check for Updates", lang),
                    icon = Icons.Default.SystemUpdate,
                    accentColor = NavySurface,
                    enabled = !state.updateChecking && state.updateDownloadPct == null,
                    onClick = { vm.checkForUpdates(silent = false) }
                )
                if (state.updateInfo?.hasUpdate == true) {
                    TvActionButton(
                        text = "${Loc.t("Download & Install APK", lang)} (v${state.updateInfo.version})",
                        icon = Icons.Default.CheckCircle,
                        accentColor = RoyalGold,
                        contentColor = NavyMain,
                        enabled = state.updateDownloadPct == null,
                        onClick = { vm.downloadAndInstallApkUpdate() }
                    )
                }
            }
        }

        // Remote Control Tips Card
        SettingsCard(title = "Android TV Remote") {
            Text(Loc.t("Remote Tip", lang), color = TextMuted, fontSize = 13.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(14.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        content()
    }
}

@Composable
private fun EmptyStatePrompt(message: String, buttonText: String, onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(message, color = TextMuted, fontSize = 15.sp)
            TvActionButton(
                text = buttonText,
                accentColor = RoyalGold,
                contentColor = NavyMain,
                onClick = onClick
            )
        }
    }
}
