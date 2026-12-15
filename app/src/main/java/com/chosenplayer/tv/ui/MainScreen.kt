package com.chosenplayer.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
import com.chosenplayer.tv.player.ActiveRecordingState
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.components.TvFocusCard
import com.chosenplayer.tv.ui.components.TvFocusCardStateful
import com.chosenplayer.tv.ui.components.TvMarqueeText
import com.chosenplayer.tv.ui.components.TvNavRailButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ChosenPlayerAppRoot(
    vm: AppViewModel,
    onConfirmExit: () -> Unit
) {
    val state by vm.ui.collectAsState()
    val pState by vm.player.state.collectAsState()
    val recState by vm.recorder.active.collectAsState()
    val recFiles by vm.recorder.files.collectAsState()
    val lang = state.language
    val density = LocalDensity.current

    val liveCatListState = rememberLazyListState()
    val liveChannelListState = rememberLazyListState()
    var previewBounds by remember { mutableStateOf<Rect?>(null) }

    Box(modifier = Modifier.fillMaxSize().background(if (state.isFullscreen) Color.Black else NavyMain)) {
        // Layer 1: Main TV Workspace (only mounted when NOT fullscreen and splash finished)
        if (!state.isFullscreen && !state.showSplash) {
            val screenWidthDp = LocalConfiguration.current.screenWidthDp
            val isCompactPhone = screenWidthDp < 720

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(NavyMain)
            ) {
                NavigationSidebar(
                    state = state,
                    recordingsCount = recFiles.size,
                    isRecording = recState.isRecording,
                    compact = isCompactPhone,
                    onSelectSection = { vm.setSection(it) }
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TopHeaderStrip(
                        state = state,
                        recState = recState,
                        onStopRecording = { vm.stopRecording() },
                        onOpenThemes = { vm.openThemesDialog() },
                        onToggleLanguage = {
                            vm.setLanguage(if (state.language == "he") "en" else "he")
                        }
                    )

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (state.section) {
                            MainSection.SEARCH -> SearchWorkspace(vm = vm, state = state, recState = recState)
                            MainSection.LIVE_TV -> LiveTvWorkspace(
                                vm = vm,
                                state = state,
                                recState = recState,
                                isCompact = isCompactPhone,
                                catListState = liveCatListState,
                                channelListState = liveChannelListState,
                                onPreviewBoundsChanged = { previewBounds = it }
                            )
                            MainSection.EPG_GRID -> EpgGridWorkspace(vm = vm, state = state)
                            MainSection.LIVE_SPORTS -> LiveSportsWorkspace(vm = vm, state = state)
                            MainSection.VOD -> VodWorkspace(vm = vm, state = state)
                            MainSection.SERIES -> SeriesWorkspace(vm = vm, state = state)
                            MainSection.RADIO -> RadioWorkspace(vm = vm, state = state)
                            MainSection.FAVORITES -> FavoritesWorkspace(vm = vm, state = state)
                            MainSection.HISTORY -> HistoryWorkspace(vm = vm, state = state)
                            MainSection.RECORDINGS -> RecordingsWorkspace(vm = vm, recState = recState, files = recFiles, lang = lang)
                            MainSection.SERVERS -> ServersWorkspace(vm = vm, state = state)
                            MainSection.SETTINGS -> SettingsWorkspace(vm = vm, state = state)
                        }
                    }
                }
            }
        }

        // Layer 2: ONE SINGLE PERSISTENT Hardware SurfaceView ExoPlayerSurface (0ms Fullscreen <-> Preview)
        val showMiniPreview = !state.showSplash &&
            !state.isFullscreen &&
            state.section == MainSection.LIVE_TV &&
            previewBounds != null &&
            (previewBounds?.width ?: 0f) > 20f &&
            (previewBounds?.height ?: 0f) > 20f

        val videoModifier = when {
            state.isFullscreen && !state.showSplash -> Modifier.fillMaxSize()
            showMiniPreview -> {
                val r = previewBounds!!
                with(density) {
                    Modifier
                        .absoluteOffset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                        .size(r.width.toDp(), r.height.toDp())
                }
            }
            else -> Modifier.absoluteOffset(x = (-4000).dp, y = (-4000).dp).size(1.dp)
        }

        ExoPlayerSurface(
            chosenPlayer = vm.player,
            resizeMode = pState.resizeMode,
            modifier = videoModifier
        )

        if (showMiniPreview && pState.isBuffering) {
            val r = previewBounds!!
            Box(
                modifier = with(density) {
                    Modifier
                        .absoluteOffset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                        .size(r.width.toDp(), r.height.toDp())
                },
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp))
            }
        }

        // Layer 3: Fullscreen Live TV Side Drawer + Clean Zap Banner + VOD/Series OSD
        if (state.isFullscreen && !state.showSplash) {
            FullscreenControlsOverlay(
                vm = vm,
                appState = state,
                chosenPlayer = vm.player,
                recordingState = recState,
                lang = lang,
                onExitFullscreen = { vm.setFullscreen(false) },
                onZapChannel = { vm.zapChannel(it) },
                onOpenSubtitles = { vm.openSubtitlesSearch() }
            )
        }

        // Layer 4: Animated Fullscreen Launch Splash Screen (Fix #11)
        if (state.showSplash) {
            LaunchSplashScreen(onFinished = { vm.dismissSplash() })
        }
    }

    // Themes Selector Dialog
    if (state.showThemesDialog) {
        ThemesDialog(
            currentThemeId = state.themeId,
            lang = lang,
            onSelectTheme = { vm.setTheme(it) },
            onDismiss = { vm.closeThemesDialog() }
        )
    }

    // Manage Groups & Hidden Categories Dialog (v2.0)
    if (state.showManageGroupsDialog) {
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
        if (activeSrv != null) {
            ManageGroupsDialog(
                serverId = activeSrv.profile.id,
                categories = activeSrv.liveCategories,
                hiddenCategories = state.hiddenCategories,
                customGroups = state.customGroups,
                lang = lang,
                onToggleHideCategory = { catId -> vm.toggleHideCategory(activeSrv.profile.id, catId) },
                onUnhideAll = { vm.unhideAllCategoriesAndChannels() },
                onCreateCustomGroup = { vm.createCustomGroup(it) },
                onDeleteCustomGroup = { vm.deleteCustomGroup(it) },
                onDismiss = { vm.closeManageGroupsDialog() }
            )
        }
    }

    // Parental Controls PIN Prompt Dialog (v2.0)
    if (state.showPinDialog) {
        PinPromptDialog(
            mode = state.pinDialogMode,
            errorText = state.pinError,
            lang = lang,
            onSubmit = { vm.submitPin(it) },
            onDismiss = { vm.closePinDialog() }
        )
    }

    // Exit Confirmation Dialog (Fix #3)
    if (state.showExitDialog) {
        ExitConfirmDialog(
            lang = lang,
            onConfirmExit = onConfirmExit,
            onDismiss = { vm.dismissExitDialog() }
        )
    }

    // VOD IMDb Movie Details Modal
    val vodDetails = state.vodDetailsItem
    if (vodDetails != null) {
        val resumeMs = state.watchProgress[vodDetails.uniqueKey]?.positionMs ?: 0L
        val inWl = state.watchlist.any { it.mediaKey == vodDetails.uniqueKey }
        VodDetailsDialog(
            movie = vodDetails,
            imdb = if (state.selectedVod?.uniqueKey == vodDetails.uniqueKey) state.selectedImdb else null,
            loadingImdb = state.imdbLoading,
            resumePositionMs = resumeMs,
            inWatchlist = inWl,
            lang = lang,
            onPlay = { vm.playVod(vodDetails, startPositionMs = resumeMs) },
            onPlayFromStart = { vm.playVod(vodDetails, startPositionMs = 0L) },
            onToggleWatchlist = { vm.toggleWatchlistVod(vodDetails) },
            onOpenExternal = { vm.openVodInExternalPlayer(vodDetails) },
            onSubtitles = { vm.openSubtitlesSearch() },
            onDismiss = { vm.closeVodDetails() }
        )
    }

    // Series Details, Seasons & Episodes Modal
    val seriesDetails = state.seriesDetailsItem
    if (seriesDetails != null) {
        val inWl = state.watchlist.any { it.mediaKey == seriesDetails.uniqueKey }
        SeriesDetailsDialog(
            series = seriesDetails,
            imdb = if (state.selectedSeries?.uniqueKey == seriesDetails.uniqueKey) state.selectedImdb else null,
            loadingImdb = state.imdbLoading,
            seasonsLoading = state.seasonsLoading,
            episodesLoading = state.episodesLoading,
            seasons = state.seasons,
            selectedSeason = state.selectedSeason,
            episodes = state.episodes,
            watchedEpisodes = state.watchedEpisodes,
            inWatchlist = inWl,
            lang = lang,
            onSelectSeason = { vm.selectSeason(it) },
            onPlayEpisode = { ep -> vm.playEpisode(seriesDetails, ep) },
            onToggleWatchlist = { vm.toggleWatchlistSeries(seriesDetails) },
            onSearchEpisodeSubtitles = { ep -> vm.openSubtitlesSearch(ep.seasonNumber, ep.episodeNumber) },
            onDismiss = { vm.closeSeriesDetails() }
        )
    }

    // Long-press Channel Context Menu (Catchup / Record / Play / Favorites / External / Custom Groups / Hide)
    val ctxChannel = state.contextMenuChannel
    if (ctxChannel != null) {
        ChannelActionsDialog(
            channel = ctxChannel,
            isFavorite = ctxChannel.uniqueKey in state.favorites,
            isRecordingThisChannel = recState.isRecording && recState.channelKey == ctxChannel.uniqueKey,
            isRecordingAny = recState.isRecording,
            customGroups = state.customGroups,
            lang = lang,
            onPlayFullscreen = {
                vm.closeChannelContextMenu()
                vm.playChannel(ctxChannel, goFullscreen = true)
            },
            onOpenCatchup = { vm.openCatchupForChannel(ctxChannel) },
            onToggleRecord = { vm.toggleRecordChannel(ctxChannel) },
            onToggleFavorite = {
                vm.toggleFavorite(ctxChannel)
                vm.closeChannelContextMenu()
            },
            onOpenExternal = { vm.openChannelInExternalPlayer(ctxChannel) },
            onAssignEpg = { vm.openAssignEpgDialog(ctxChannel) },
            onHideChannel = { vm.toggleHideChannel(ctxChannel) },
            onToggleCustomGroup = { gId -> vm.toggleChannelInCustomGroup(gId, ctxChannel) },
            onDismiss = { vm.closeChannelContextMenu() }
        )
    }

    if (state.showServerDialog) {
        ServerEditorDialog(
            existing = state.editingServer,
            lang = lang,
            onDismiss = { vm.closeServerDialog() },
            onSave = { id, name, type, url, user, pass, mac, epg, ua ->
                vm.saveServer(id, name, type, url, user, pass, mac, epg, ua)
            }
        )
    }

    if (state.showSubtitlesDialog) {
        SubtitlesSearchDialog(
            headerContext = state.subtitleHeaderContext,
            loading = state.subtitlesLoading,
            results = state.subtitleResults,
            message = state.subtitleMessage,
            lang = lang,
            onSelect = { vm.loadSubtitle(it) },
            onDismiss = { vm.closeSubtitlesDialog() }
        )
    }

    val assignCh = state.assignEpgChannel
    if (assignCh != null) {
        AssignEpgDialog(
            channel = assignCh,
            searchResults = { q -> vm.epgEngine.searchIndexedChannels(q) },
            lang = lang,
            onAssign = { xmlId, off -> vm.assignManualEpg(assignCh, xmlId, off) },
            onDismiss = { vm.closeAssignEpgDialog() }
        )
    }

    val epgAct = state.epgGridProgramAction
    if (epgAct != null) {
        EpgProgramActionDialog(
            channel = epgAct.first,
            program = epgAct.second,
            lang = lang,
            onSetReminder = { vm.addProgramReminder(epgAct.first, epgAct.second) },
            onScheduleRecording = { vm.scheduleRecording(epgAct.first, epgAct.second) },
            onDismiss = { vm.closeEpgProgramAction() }
        )
    }

    if (state.showCatchupDialog) {
        CatchupArchiveDialog(
            channel = state.catchupChannel,
            loading = state.catchupLoading,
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
    recordingsCount: Int,
    isRecording: Boolean,
    compact: Boolean,
    onSelectSection: (MainSection) -> Unit
) {
    val lang = state.language
    val onlineCount = state.servers.count { it.connected }
    val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    val radioCount = activeSrv?.radioChannels?.size ?: 0
    val updateBadge = if (state.updateInfo?.hasUpdate == true) "NEW" else null

    Column(
        modifier = Modifier
            .width(if (compact) 156.dp else 218.dp)
            .fillMaxHeight()
            .background(NavyDeep)
            .border(1.dp, NavyBorder.copy(alpha = 0.75f))
            .padding(horizontal = 10.dp, vertical = 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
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
                modifier = Modifier.size(38.dp)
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

        Spacer(modifier = Modifier.height(6.dp))

        // Dedicated Search button (first item below THE CORONATION, above Live TV — keyboard NEVER pops up on focus!)
        TvNavRailButton(
            label = Loc.t("Search", lang),
            icon = Icons.Default.Search,
            selected = state.section == MainSection.SEARCH,
            onClick = { onSelectSection(MainSection.SEARCH) }
        )

        TvNavRailButton(
            label = Loc.t("Live TV", lang),
            icon = Icons.Default.LiveTv,
            selected = state.section == MainSection.LIVE_TV,
            onClick = { onSelectSection(MainSection.LIVE_TV) }
        )
        TvNavRailButton(
            label = Loc.t("EPG Guide", lang),
            icon = Icons.Default.CalendarMonth,
            selected = state.section == MainSection.EPG_GRID,
            onClick = { onSelectSection(MainSection.EPG_GRID) }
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
        // Fix #4: Radio section right in the left sidebar!
        TvNavRailButton(
            label = Loc.t("Radio", lang),
            icon = Icons.Default.Radio,
            selected = state.section == MainSection.RADIO,
            badge = radioCount.takeIf { it > 0 }?.toString(),
            onClick = { onSelectSection(MainSection.RADIO) }
        )
        TvNavRailButton(
            label = Loc.t("Favorites", lang),
            icon = Icons.Default.Star,
            selected = state.section == MainSection.FAVORITES,
            badge = state.favorites.size.takeIf { it > 0 }?.toString(),
            onClick = { onSelectSection(MainSection.FAVORITES) }
        )
        TvNavRailButton(
            label = Loc.t("History", lang),
            icon = Icons.Default.History,
            selected = state.section == MainSection.HISTORY,
            badge = state.recentChannelKeys.size.takeIf { it > 0 }?.toString(),
            onClick = { onSelectSection(MainSection.HISTORY) }
        )
        TvNavRailButton(
            label = Loc.t("Recordings", lang),
            icon = Icons.Default.FiberManualRecord,
            selected = state.section == MainSection.RECORDINGS,
            badge = if (isRecording) "REC" else recordingsCount.takeIf { it > 0 }?.toString(),
            onClick = { onSelectSection(MainSection.RECORDINGS) }
        )
        TvNavRailButton(
            label = Loc.t("Servers", lang),
            icon = Icons.Default.Dns,
            selected = state.section == MainSection.SERVERS,
            badge = "$onlineCount/${state.servers.size}",
            onClick = { onSelectSection(MainSection.SERVERS) }
        )

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = NavyBorder.copy(alpha = 0.7f))
        Spacer(modifier = Modifier.height(4.dp))

        TvNavRailButton(
            label = Loc.t("Settings", lang),
            icon = Icons.Default.Settings,
            selected = state.section == MainSection.SETTINGS,
            badge = updateBadge,
            onClick = { onSelectSection(MainSection.SETTINGS) }
        )

        Text(
            text = "Android TV · v${BuildConfig.VERSION_NAME}",
            color = TextMuted,
            fontSize = 10.sp,
            modifier = Modifier.padding(start = 10.dp, top = 4.dp)
        )
    }
}

@Composable
private fun TopHeaderStrip(
    state: AppUiState,
    recState: ActiveRecordingState,
    onStopRecording: () -> Unit,
    onOpenThemes: () -> Unit,
    onToggleLanguage: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(12.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 7.dp),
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
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.statusBanner.isNotBlank()) {
                Text(
                    text = "·  ${state.statusBanner}",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (recState.isRecording) {
                val mb = String.format(Locale.US, "%.1f MB", recState.bytesWritten / (1024.0 * 1024.0))
                TvActionButton(
                    text = "● REC $mb",
                    accentColor = DangerRed,
                    onClick = onStopRecording
                )
            }
            TvActionButton(
                text = Loc.t("Themes", state.language),
                icon = Icons.Default.Palette,
                accentColor = NavySurface,
                onClick = onOpenThemes
            )
            TvActionButton(
                text = if (state.language == "he") "🌐 עברית" else "🌐 English",
                accentColor = NavySurface,
                onClick = onToggleLanguage
            )
        }
    }
}

// ==================== 0. DEDICATED SEARCH WORKSPACE (CHANNELS + EPG, LIKE LIVE SPORTS) ====================

@Composable
private fun SearchWorkspace(
    vm: AppViewModel,
    state: AppUiState,
    recState: ActiveRecordingState
) {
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
    val hasQuery = state.liveSearchQuery.trim().isNotEmpty()
    val results = remember(state.activeServerId, state.liveSearchQuery, state.liveSearchEpgHits, activeServer.liveChannels) {
        if (hasQuery) vm.getDisplayedLiveChannels() else emptyList()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateTimeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Top Row: Server Switcher (if >1) + Search Field + Clear Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "srchsrv_${idx}_${s.profile.id}" }) { _, srv ->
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
                placeholder = { Text(Loc.t("Search channels & EPG (e.g. Boston)...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = {
                    if (state.liveSearchingEpg) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Search, contentDescription = null, tint = TurqBright)
                    }
                },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedContainerColor = NavySurface,
                    unfocusedContainerColor = NavyPanel,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = RoyalGold
                ),
                modifier = Modifier.weight(1f).height(54.dp)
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

        // Status strip showing result count & remote tip
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (!hasQuery) Loc.t("Type a channel, team, or program name to search", lang)
                else "${results.size} ${Loc.t("Channels", lang)} · ${Loc.t("Searching channels & EPG", lang)}",
                color = RoyalGoldLight,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            if (results.isNotEmpty()) {
                Text(
                    text = Loc.t("Press Down after closing keyboard to browse results", lang),
                    color = TurqBright,
                    fontSize = 11.sp
                )
            }
        }

        // Full-width Results List directly underneath (no categories pane, just like Live Sports!)
        if (!hasQuery) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = TurqBright.copy(alpha = 0.65f), modifier = Modifier.size(54.dp))
                    Text(
                        text = Loc.t("Type a channel, team, or program name to search", lang),
                        color = TextSecondary,
                        fontSize = 15.sp
                    )
                }
            }
        } else if (results.isEmpty() && !state.liveSearchingEpg) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(Loc.t("No channels found", lang), color = TextMuted, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(results, key = { idx, ch -> "srch_${idx}_${ch.uniqueKey}" }) { _, ch ->
                    val isFav = ch.uniqueKey in state.favorites
                    val isRec = recState.isRecording && recState.channelKey == ch.uniqueKey
                    val epg = remember(ch.uniqueKey, state.epgRevision) {
                        vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                    }
                    val nowCheck = System.currentTimeMillis() - epg.effectiveOffset(activeServer.profile.epgOffsetMinutes) * 60_000L
                    val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }
                    val epgHit = state.liveSearchEpgHits[ch.uniqueKey]

                    TvFocusCardStateful(
                        onClick = { vm.playChannel(ch, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(ch) },
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (ch.logoUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ch.logoUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(NavyDeep)
                                )
                            } else {
                                Icon(Icons.Default.LiveTv, contentDescription = null, tint = TurqBright, modifier = Modifier.size(28.dp))
                            }

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    TvMarqueeText(
                                        text = ch.name,
                                        isFocused = focused,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isRec) Text("● REC", color = DangerRed, fontSize = 11.sp, fontWeight = FontWeight.Black)
                                    if (ch.hasArchive) Text("↺", color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    if (isFav) Text("★", color = RoyalGold, fontSize = 13.sp)
                                }
                                if (ch.categoryName.isNotBlank()) {
                                    Text(
                                        text = ch.categoryName,
                                        color = TextMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1.45f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (epgHit != null) {
                                    val isHitLive = epgHit.isLiveAt(nowCheck)
                                    val isHitFuture = epgHit.startUtcMs > nowCheck
                                    val badge = when {
                                        isHitLive -> "● LIVE ${timeFmt.format(Date(epgHit.startUtcMs))}–${timeFmt.format(Date(epgHit.endUtcMs))}"
                                        isHitFuture -> "🕒 ${dateTimeFmt.format(Date(epgHit.startUtcMs))}"
                                        else -> "↺ ${Loc.t("Aired", lang)} ${dateTimeFmt.format(Date(epgHit.startUtcMs))}"
                                    }
                                    TvMarqueeText(
                                        text = epgHit.title,
                                        isFocused = focused,
                                        color = if (isHitLive) RoyalGoldLight else TurqBright,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                    Text(badge, color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    if (isHitLive) {
                                        LinearProgressIndicator(
                                            progress = { epgHit.progressAt(nowCheck) },
                                            color = RoyalGold,
                                            trackColor = NavyDeep,
                                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
                                        )
                                    }
                                } else if (nowProg != null) {
                                    TvMarqueeText(
                                        text = "● ${nowProg.title}",
                                        isFocused = focused,
                                        color = TurqBright,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "${timeFmt.format(Date(nowProg.startUtcMs))} – ${timeFmt.format(Date(nowProg.endUtcMs))}",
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

// ==================== 1. LIVE TV WORKSPACE (FIX #2 INSTANT CATEGORY FOCUS + FIX #5 MARQUEE) ====================

@Composable
private fun LiveTvWorkspace(
    vm: AppViewModel,
    state: AppUiState,
    recState: ActiveRecordingState,
    isCompact: Boolean,
    catListState: LazyListState,
    channelListState: LazyListState,
    onPreviewBoundsChanged: (Rect?) -> Unit
) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    if (connectedServers.isEmpty()) {
        LaunchedEffect(Unit) { onPreviewBoundsChanged(null) }
        if (state.autoConnectingOnStartup || state.servers.any { it.busy }) {
            val busySrv = state.servers.firstOrNull { it.busy }
            val prog = (busySrv?.connectProgress ?: 0.15f).coerceIn(0.05f, 1.0f)
            val pct = (prog * 100).toInt()
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 340.dp, max = 500.dp)
                        .background(NavyPanel, RoundedCornerShape(16.dp))
                        .border(1.5.dp, RoyalGold.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                        Text(
                            text = "${busySrv?.profile?.name ?: Loc.t("Loading server...", lang)}  ·  $pct%",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { prog },
                        color = RoyalGold,
                        trackColor = NavyDeep,
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                    )
                    Text(
                        text = busySrv?.statusText?.ifBlank { state.statusBanner } ?: Loc.t("Connecting...", lang),
                        color = TurqBright,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else {
            EmptyStatePrompt(
                message = if (state.servers.isEmpty()) Loc.t("No servers configured", lang) else Loc.t("Connect a server first", lang),
                buttonText = Loc.t("Servers", lang),
                onClick = { vm.setSection(MainSection.SERVERS) }
            )
        }
        return
    }

    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.first()
    val channels = remember(state.activeServerId, state.selectedCategoryId, state.liveSearchQuery, state.liveSearchEpgHits, activeServer.liveChannels) {
        vm.getDisplayedLiveChannels()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateTimeFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    val selectedChannelFocus = remember { FocusRequester() }

    LaunchedEffect(state.fullscreenExitNonce) {
        if (state.fullscreenExitNonce > 0 && channels.isNotEmpty()) {
            val targetIdx = state.selectedChannel?.let { sel ->
                channels.indexOfFirst { it.uniqueKey == sel.uniqueKey }
            }?.takeIf { it >= 0 } ?: 0
            channelListState.scrollToItem(targetIdx)
            delay(80)
            runCatching { selectedChannelFocus.requestFocus() }
        }
    }

    LaunchedEffect(state.categorySwitchNonce) {
        if (state.categorySwitchNonce > 0) {
            channelListState.scrollToItem(0)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (connectedServers.size > 1 || state.liveSearchQuery.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (connectedServers.size > 1) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        itemsIndexed(connectedServers, key = { idx, s -> "${idx}_${s.profile.id}" }) { _, srv ->
                            TvActionButton(
                                text = srv.profile.name,
                                accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                                onClick = { vm.selectActiveServer(srv.profile.id) }
                            )
                        }
                    }
                }
                if (state.liveSearchQuery.isNotEmpty()) {
                    Text(
                        text = "🔍 \"${state.liveSearchQuery.trim()}\" (${channels.size})",
                        color = RoyalGoldLight,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Left Categories Column — Fix #2: Instant preview on focus without pressing OK!
            if (!isCompact) {
                LazyColumn(
                    state = catListState,
                    modifier = Modifier
                        .width(190.dp)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item(key = "cat_manage") {
                        TvActionButton(
                            text = Loc.t("Manage Groups", lang),
                            icon = Icons.Default.Tune,
                            accentColor = NavySurface,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { vm.openManageGroupsDialog() }
                        )
                    }
                    item(key = "cat_all") {
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory("*") },
                            onFocused = { vm.onCategoryFocused("*") },
                            selected = state.selectedCategoryId == "*" && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            TvMarqueeText(
                                text = "${Loc.t("All Categories", lang)} (${activeServer.liveChannels.size})",
                                isFocused = focused,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                    itemsIndexed(state.customGroups, key = { idx, g -> "cg_${idx}_${g.id}" }) { _, grp ->
                        val cid = "custom:${grp.id}"
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory(cid) },
                            onFocused = { vm.onCategoryFocused(cid) },
                            selected = state.selectedCategoryId == cid && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            TvMarqueeText(
                                text = "★ ${grp.name} (${grp.channelKeys.size})",
                                isFocused = focused,
                                color = RoyalGoldLight,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                    val visibleLiveCats = activeServer.liveCategories.filter { "${activeServer.profile.id}|${it.id}" !in state.hiddenCategories }
                    itemsIndexed(visibleLiveCats, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                        TvFocusCardStateful(
                            onClick = { vm.selectCategory(cat.id) },
                            onFocused = { vm.onCategoryFocused(cat.id) },
                            selected = state.selectedCategoryId == cat.id && state.liveSearchQuery.isBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            TvMarqueeText(
                                text = cat.name,
                                isFocused = focused,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }

            // Center Channels List — Fix #5: Marquee scrolling on long channel names when focused!
            Column(
                modifier = Modifier
                    .weight(1.0f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${channels.size} ${Loc.t("Channels", lang)}",
                        color = RoyalGoldLight,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (state.liveSearchingEpg) {
                            CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(11.dp), strokeWidth = 1.6.dp)
                        }
                        Text(
                            text = if (state.liveSearchQuery.isNotBlank()) Loc.t("Searching channels & EPG", lang)
                            else Loc.t("Long-press OK for Catchup & Record", lang),
                            color = TurqBright,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (channels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(Loc.t("No channels found", lang), color = TextMuted)
                    }
                } else {
                    val targetFocusKey = state.selectedChannel?.uniqueKey ?: channels.first().uniqueKey
                    LazyColumn(
                        state = channelListState,
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(channels, key = { idx, ch -> "${idx}_${ch.uniqueKey}" }) { _, ch ->
                            val isSelected = state.selectedChannel?.uniqueKey == ch.uniqueKey
                            val isPreviewing = state.previewingChannelKey == ch.uniqueKey
                            val isFav = ch.uniqueKey in state.favorites
                            val isRec = recState.isRecording && recState.channelKey == ch.uniqueKey
                            val epg = remember(ch.uniqueKey, state.epgRevision) {
                                vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                            }
                            val nowCheck = System.currentTimeMillis() - epg.effectiveOffset(activeServer.profile.epgOffsetMinutes) * 60_000L
                            val nowProg = epg.programs.firstOrNull { it.isLiveAt(nowCheck) }

                            val cardModifier = if (ch.uniqueKey == targetFocusKey) {
                                Modifier.fillMaxWidth().focusRequester(selectedChannelFocus)
                            } else {
                                Modifier.fillMaxWidth()
                            }

                            TvFocusCardStateful(
                                onClick = { vm.onChannelClickedInLiveList(ch, isCompact) },
                                onLongClick = { vm.openChannelContextMenu(ch) },
                                onFocused = { vm.onChannelFocused(ch) },
                                selected = isPreviewing || isSelected,
                                modifier = cardModifier
                            ) { focused ->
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
                                            if (isPreviewing) {
                                                Text("▶", color = RoyalGold, fontSize = 12.sp, fontWeight = FontWeight.Black)
                                            }
                                            TvMarqueeText(
                                                text = ch.name,
                                                isFocused = focused,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (isRec) {
                                                Text("● REC", color = DangerRed, fontSize = 11.sp, fontWeight = FontWeight.Black)
                                            }
                                            if (ch.hasArchive) {
                                                Text("↺", color = TurqBright, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                            }
                                            if (isFav) {
                                                Text("★", color = RoyalGold, fontSize = 13.sp)
                                            }
                                        }
                                        val searchEpgHit = if (state.liveSearchQuery.isNotBlank()) state.liveSearchEpgHits[ch.uniqueKey] else null
                                        if (searchEpgHit != null) {
                                            val isHitLive = searchEpgHit.isLiveAt(nowCheck)
                                            val isHitFuture = searchEpgHit.startUtcMs > nowCheck
                                            val badgePrefix = when {
                                                isHitLive -> "● LIVE ${timeFmt.format(Date(searchEpgHit.startUtcMs))}"
                                                isHitFuture -> "🕒 ${dateTimeFmt.format(Date(searchEpgHit.startUtcMs))}"
                                                else -> "↺ ${Loc.t("Aired", lang)} ${dateTimeFmt.format(Date(searchEpgHit.startUtcMs))}"
                                            }
                                            Text(
                                                text = "$badgePrefix · ${searchEpgHit.title}",
                                                color = if (isHitLive) RoyalGoldLight else TurqBright,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (isHitLive) {
                                                LinearProgressIndicator(
                                                    progress = { searchEpgHit.progressAt(nowCheck) },
                                                    color = RoyalGold,
                                                    trackColor = NavyDeep,
                                                    modifier = Modifier.fillMaxWidth().height(3.dp)
                                                )
                                            }
                                        } else if (nowProg != null) {
                                            Text(
                                                text = "${timeFmt.format(Date(nowProg.startUtcMs))} · ${nowProg.title}",
                                                color = TurqBright,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            LinearProgressIndicator(
                                                progress = { nowProg.progressAt(nowCheck) },
                                                color = RoyalGold,
                                                trackColor = NavyDeep,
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

            // Right Pane: Mini-Preview Slot + D-Pad Focusable & Scrollable Bottom-Right EPG Box
            if (!isCompact) {
                val sel = state.selectedChannel ?: channels.firstOrNull()
                val selEpg = remember(sel?.uniqueKey, state.epgRevision) {
                    sel?.let { vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, it) }
                }
                val checkMs = System.currentTimeMillis() - (selEpg?.effectiveOffset(activeServer.profile.epgOffsetMinutes) ?: 0) * 60_000L
                val curProg = selEpg?.programs?.firstOrNull { it.isLiveAt(checkMs) }
                val upcomingProgs = selEpg?.programs?.filter { it.startUtcMs > checkMs }?.take(3) ?: emptyList()

                val epgScrollState = rememberScrollState()
                val epgScope = rememberCoroutineScope()
                var epgFocused by remember { mutableStateOf(false) }

                LaunchedEffect(sel?.uniqueKey) {
                    epgScrollState.scrollTo(0)
                }

                Column(
                    modifier = Modifier
                        .weight(1.22f)
                        .fillMaxHeight()
                        .background(NavyPanel, RoundedCornerShape(12.dp))
                        .border(1.dp, NavyBorder.copy(alpha = 0.75f), RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black)
                            .border(1.5.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .onGloballyPositioned { coords ->
                                onPreviewBoundsChanged(coords.boundsInRoot())
                            }
                    )

                    if (sel != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = sel.name,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TvActionButton(
                                text = Loc.t("Watch Fullscreen", lang),
                                icon = Icons.Default.Fullscreen,
                                accentColor = RoyalGold,
                                contentColor = NavyDeep,
                                onClick = {
                                    if (state.previewingChannelKey == sel.uniqueKey) vm.setFullscreen(true)
                                    else vm.playChannel(sel, goFullscreen = true)
                                }
                            )
                            TvActionButton(
                                text = "↺",
                                accentColor = if (sel.hasArchive) TurqAccent else NavySurface,
                                onClick = { vm.openCatchupForChannel(sel) }
                            )
                            val isRecSel = recState.isRecording && recState.channelKey == sel.uniqueKey
                            TvActionButton(
                                text = if (isRecSel) "⏹" else "⏺",
                                accentColor = if (isRecSel) DangerRed else Color(0xFFB91C1C),
                                onClick = { vm.toggleRecordChannel(sel) }
                            )
                            TvActionButton(
                                text = if (sel.uniqueKey in state.favorites) "★" else "☆",
                                accentColor = NavySurface,
                                onClick = { vm.toggleFavorite(sel) }
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (epgFocused) EpgPanelFocusedBg else EpgPanelBg)
                                .border(
                                    width = if (epgFocused) 2.8.dp else 1.5.dp,
                                    color = if (epgFocused) RoyalGold else RoyalGold.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .onFocusChanged { epgFocused = it.isFocused }
                                .focusable()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (ev.nativeKeyEvent.keyCode) {
                                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (epgScrollState.value < epgScrollState.maxValue) {
                                                epgScope.launch { epgScrollState.animateScrollBy(140f) }
                                                true
                                            } else false
                                        }
                                        KeyEvent.KEYCODE_DPAD_UP -> {
                                            if (epgScrollState.value > 0) {
                                                epgScope.launch { epgScrollState.animateScrollBy(-140f) }
                                                true
                                            } else false
                                        }
                                        else -> false
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .verticalScroll(epgScrollState),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (curProg != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "● ${Loc.t("Now Airing", lang)}  ${timeFmt.format(Date(curProg.startUtcMs))} – ${timeFmt.format(Date(curProg.endUtcMs))}",
                                        color = TurqBright,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    val rightTag = if (epgScrollState.maxValue > 0) {
                                        if (epgFocused) Loc.t("Scroll ▲▼", lang) else "${curProg.remainingMinutesAt(checkMs)} ${Loc.t("min left", lang)} · ▲▼"
                                    } else {
                                        "${curProg.remainingMinutesAt(checkMs)} ${Loc.t("min left", lang)}"
                                    }
                                    Text(
                                        text = rightTag,
                                        color = RoyalGoldLight,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }

                                Text(
                                    text = curProg.title,
                                    color = Color.White,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Black,
                                    lineHeight = 25.sp
                                )

                                LinearProgressIndicator(
                                    progress = { curProg.progressAt(checkMs) },
                                    color = RoyalGold,
                                    trackColor = NavyDeep,
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                                )

                                if (curProg.description.isNotBlank()) {
                                    Text(
                                        text = curProg.description,
                                        color = Color(0xFFF1F5F9),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        lineHeight = 21.sp
                                    )
                                }
                            } else {
                                Text(
                                    text = Loc.t("No guide data", lang),
                                    color = TextSecondary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            if (upcomingProgs.isNotEmpty()) {
                                HorizontalDivider(color = NavyBorder)
                                Text(
                                    text = Loc.t("Up Next", lang),
                                    color = RoyalGold,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                upcomingProgs.forEach { nxt ->
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "${timeFmt.format(Date(nxt.startUtcMs))} – ${timeFmt.format(Date(nxt.endUtcMs))}  ·  ${nxt.title}",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (nxt.description.isNotBlank()) {
                                            Text(
                                                text = nxt.description,
                                                color = TextSecondary,
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp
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
    }
}

// ==================== 1B. FULL HORIZONTAL EPG GRID WORKSPACE (v2.1) ====================

@Composable
private fun EpgGridWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId } ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    val channels = remember(state.activeServerId, state.selectedCategoryId, activeServer.liveChannels) {
        vm.getDisplayedLiveChannels().take(120)
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
    val windowStartMs = System.currentTimeMillis() + state.epgGridOffsetHours * 3_600_000L
    val windowEndMs = windowStartMs + 6L * 3_600_000L

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Timeline navigation header (-2h / Now / +2h)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NavyPanel, RoundedCornerShape(12.dp))
                .border(1.dp, NavyBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${Loc.t("EPG Guide", lang)}  ·  ${dateFmt.format(Date(windowStartMs))} – ${timeFmt.format(Date(windowEndMs))}",
                color = RoyalGoldLight,
                fontSize = 14.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvActionButton(text = "-2h", accentColor = NavySurface, onClick = { vm.shiftEpgGridHours(-2) })
                TvActionButton(
                    text = Loc.t("Now", lang),
                    accentColor = if (state.epgGridOffsetHours == 0) RoyalGold else NavySurface,
                    contentColor = if (state.epgGridOffsetHours == 0) NavyDeep else Color.White,
                    onClick = { vm.resetEpgGridNow() }
                )
                TvActionButton(text = "+2h", accentColor = NavySurface, onClick = { vm.shiftEpgGridHours(+2) })
            }
        }

        // Horizontal EPG Grid rows (Channel on left x Programs horizontally on right)
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(channels, key = { idx, ch -> "grid_${idx}_${ch.uniqueKey}" }) { _, ch ->
                val epg = remember(ch.uniqueKey, state.epgRevision) {
                    vm.epgEngine.resolve(activeServer.profile.epgOffsetMinutes, ch)
                }
                val effOffsetMs = epg.effectiveOffset(activeServer.profile.epgOffsetMinutes) * 60_000L
                val nowCheck = System.currentTimeMillis() - effOffsetMs
                val visibleProgs = remember(epg, state.epgGridOffsetHours) {
                    epg.programs.filter { p ->
                        p.endUtcMs > (windowStartMs - effOffsetMs) && p.startUtcMs < (windowEndMs - effOffsetMs)
                    }.take(8)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NavyPanel, RoundedCornerShape(10.dp))
                        .border(1.dp, NavyBorder.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Channel cell
                    TvFocusCard(
                        onClick = { vm.playChannel(ch, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(ch) },
                        modifier = Modifier.width(175.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Text(ch.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (ch.hasArchive) "↺ Catchup" else ch.categoryName, color = if (ch.hasArchive) TurqBright else TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // Horizontal program blocks
                    if (visibleProgs.isEmpty()) {
                        Text(
                            text = Loc.t("No guide data", lang),
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    } else {
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(visibleProgs, key = { pIdx, p -> "gp_${pIdx}_${p.startUtcMs}" }) { _, prog ->
                                val isLive = prog.isLiveAt(nowCheck)
                                val isPast = prog.endUtcMs <= nowCheck
                                val isFuture = prog.startUtcMs > nowCheck
                                TvFocusCard(
                                    onClick = {
                                        when {
                                            isLive -> vm.playChannel(ch, goFullscreen = true)
                                            isPast && ch.hasArchive -> vm.playCatchupProgram(ch, prog)
                                            isFuture -> vm.openEpgProgramAction(ch, prog)
                                            else -> vm.playChannel(ch, goFullscreen = true)
                                        }
                                    },
                                    selected = isLive,
                                    modifier = Modifier.width(210.dp)
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        val tag = when {
                                            isLive -> "● LIVE"
                                            isPast && ch.hasArchive -> "↺"
                                            isFuture -> "🕒"
                                            else -> ""
                                        }
                                        Text(
                                            text = "$tag ${timeFmt.format(Date(prog.startUtcMs))}–${timeFmt.format(Date(prog.endUtcMs))}",
                                            color = if (isLive) RoyalGoldLight else TurqBright,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            text = prog.title,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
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
                contentColor = if (state.sportsOnlyWithEpg) NavyDeep else Color.White,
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
                itemsIndexed(filtered, key = { idx, r -> "${idx}_${r.channel.uniqueKey}" }) { _, row ->
                    TvFocusCardStateful(
                        onClick = { vm.playChannel(row.channel, goFullscreen = true) },
                        onLongClick = { vm.openChannelContextMenu(row.channel) },
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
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
                                TvMarqueeText(
                                    text = row.channel.name,
                                    isFocused = focused,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Text(row.serverName, color = TextMuted, fontSize = 11.sp)
                            }
                            Column(modifier = Modifier.weight(1.6f)) {
                                if (row.current != null) {
                                    TvMarqueeText(
                                        text = "● ${row.current.title}",
                                        isFocused = focused,
                                        color = TurqBright,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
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

// ==================== 3. VOD (MOVIES) + FIX #9 LIVE AUTOCOMPLETE SUGGESTIONS ====================

@Composable
private fun VodWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId }
        ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "vodsrv_${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }
            OutlinedTextField(
                value = state.vodSearchQuery,
                onValueChange = { vm.onVodSearchQueryChanged(it) },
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
            if (state.vodSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.onVodSearchQueryChanged("") }
                )
            }
            TvActionButton(
                text = Loc.t("Search", lang),
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = { vm.loadVod(state.vodCategoryId, state.vodSearchQuery) }
            )
        }

        if (state.vodSearchQuery.trim().length >= 2 && (state.vodSuggestions.isNotEmpty() || state.vodSearching)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (state.vodSearching && state.vodSuggestions.isEmpty()) Loc.t("Searching...", lang)
                        else "${Loc.t("Suggestions", lang)} (${state.vodSuggestions.size})",
                        color = RoyalGoldLight,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (state.vodSearching) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(state.vodSuggestions, key = { idx, m -> "sug_${idx}_${m.uniqueKey}" }) { _, movie ->
                        TvFocusCardStateful(
                            onClick = { vm.openVodDetails(movie) },
                            modifier = Modifier.width(210.dp)
                        ) { focused ->
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AsyncImage(
                                    model = movie.posterUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp, 50.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(NavyDeep)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = movie.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (movie.rating.isNotBlank()) {
                                        Text("★ ${movie.rating}", color = RoyalGold, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (activeServer.vodCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "vod_all") {
                    TvActionButton(
                        text = Loc.t("All Categories", lang),
                        accentColor = if (state.vodCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { vm.loadVod("*", "") }
                    )
                }
                itemsIndexed(activeServer.vodCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.vodCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { vm.loadVod(cat.id, "") }
                    )
                }
            }
        }

        val continueVod = remember(state.watchProgress) { vm.getContinueWatchingForType("vod") }
        val vodWatchlist = remember(state.watchlist) { state.watchlist.filter { it.mediaType == "vod" } }
        if (state.vodSearchQuery.isBlank() && (continueVod.isNotEmpty() || vodWatchlist.isNotEmpty())) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(continueVod, key = { idx, e -> "cw_${idx}_${e.mediaKey}" }) { _, entry ->
                    TvFocusCard(
                        onClick = { vm.resumeVodFromEntry(entry) },
                        modifier = Modifier.width(205.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("▶ ${Loc.t("Continue Watching", lang)}", color = RoyalGoldLight, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            Text(entry.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            LinearProgressIndicator(
                                progress = { entry.progressFraction },
                                color = RoyalGold,
                                trackColor = NavyDeep,
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
                itemsIndexed(vodWatchlist, key = { idx, w -> "wl_${idx}_${w.mediaKey}" }) { _, wl ->
                    TvFocusCard(
                        onClick = { vm.openWatchlistVod(wl) },
                        modifier = Modifier.width(185.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("★ ${Loc.t("Watchlist", lang)}", color = TurqBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            Text(wl.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.vodLoading) {
                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.align(Alignment.Center))
            } else if (state.vodItems.isEmpty()) {
                Text(Loc.t("No movies available on this server", lang), color = TextMuted, modifier = Modifier.align(Alignment.Center))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(state.vodItems, key = { idx, m -> "${idx}_${m.uniqueKey}" }) { _, movie ->
                        val selected = state.selectedVod?.uniqueKey == movie.uniqueKey
                        TvFocusCard(
                            onClick = { vm.openVodDetails(movie) },
                            onFocused = { vm.selectVod(movie) },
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
                                        .height(190.dp)
                                        .background(NavyDeep)
                                )
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = movie.name,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (movie.rating.isNotBlank()) {
                                        Text("★ ${movie.rating}", color = RoyalGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 4. SERIES + FIX #9 LIVE AUTOCOMPLETE SUGGESTIONS ====================

@Composable
private fun SeriesWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val connectedServers = state.servers.filter { it.connected }
    val activeServer = connectedServers.firstOrNull { it.profile.id == state.activeServerId }
        ?: connectedServers.firstOrNull()
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (connectedServers.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(connectedServers, key = { idx, s -> "sersrv_${idx}_${s.profile.id}" }) { _, srv ->
                        TvActionButton(
                            text = srv.profile.name,
                            accentColor = if (srv.profile.id == activeServer.profile.id) TurqAccent else NavySurface,
                            onClick = { vm.selectActiveServer(srv.profile.id) }
                        )
                    }
                }
            }
            OutlinedTextField(
                value = state.seriesSearchQuery,
                onValueChange = { vm.onSeriesSearchQueryChanged(it) },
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
            if (state.seriesSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.onSeriesSearchQueryChanged("") }
                )
            }
            TvActionButton(
                text = Loc.t("Search", lang),
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = { vm.loadSeries(state.seriesCategoryId, state.seriesSearchQuery) }
            )
        }

        if (state.seriesSearchQuery.trim().length >= 2 && (state.seriesSuggestions.isNotEmpty() || state.seriesSearching)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, RoyalGold.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (state.seriesSearching && state.seriesSuggestions.isEmpty()) Loc.t("Searching...", lang)
                        else "${Loc.t("Suggestions", lang)} (${state.seriesSuggestions.size})",
                        color = RoyalGoldLight,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (state.seriesSearching) {
                        CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(state.seriesSuggestions, key = { idx, s -> "ssug_${idx}_${s.uniqueKey}" }) { _, series ->
                        TvFocusCardStateful(
                            onClick = { vm.openSeriesDetails(series) },
                            modifier = Modifier.width(210.dp)
                        ) { focused ->
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AsyncImage(
                                    model = series.posterUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp, 50.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(NavyDeep)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = series.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (series.rating.isNotBlank()) {
                                        Text("★ ${series.rating}", color = RoyalGold, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (activeServer.seriesCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "series_all") {
                    TvActionButton(
                        text = Loc.t("All Categories", lang),
                        accentColor = if (state.seriesCategoryId == "*") TurqAccent else NavySurface,
                        onClick = { vm.loadSeries("*", "") }
                    )
                }
                itemsIndexed(activeServer.seriesCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvActionButton(
                        text = cat.name,
                        accentColor = if (state.seriesCategoryId == cat.id) TurqAccent else NavySurface,
                        onClick = { vm.loadSeries(cat.id, "") }
                    )
                }
            }
        }

        val seriesWatchlist = remember(state.watchlist) { state.watchlist.filter { it.mediaType == "series" } }
        if (state.seriesSearchQuery.isBlank() && seriesWatchlist.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(seriesWatchlist, key = { idx, w -> "swl_${idx}_${w.mediaKey}" }) { _, wl ->
                    TvFocusCard(
                        onClick = { vm.openWatchlistSeries(wl) },
                        modifier = Modifier.width(195.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("★ ${Loc.t("Watchlist", lang)}", color = TurqBright, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            Text(wl.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.seriesLoading) {
                CircularProgressIndicator(color = RoyalGold, modifier = Modifier.align(Alignment.Center))
            } else if (state.seriesItems.isEmpty()) {
                Text(Loc.t("No series available on this server", lang), color = TextMuted, modifier = Modifier.align(Alignment.Center))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(state.seriesItems, key = { idx, s -> "${idx}_${s.uniqueKey}" }) { _, series ->
                        val selected = state.selectedSeries?.uniqueKey == series.uniqueKey
                        TvFocusCard(
                            onClick = { vm.openSeriesDetails(series) },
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
                                        .height(190.dp)
                                        .background(NavyDeep)
                                )
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        text = series.name,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (series.rating.isNotBlank()) {
                                        Text("★ ${series.rating}", color = RoyalGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 5. RADIO WORKSPACE (FIX #4) ====================

@Composable
private fun RadioWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val activeServer = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
        ?: state.servers.firstOrNull { it.connected }
    if (activeServer == null) {
        EmptyStatePrompt(Loc.t("Connect a server first", lang), Loc.t("Servers", lang)) { vm.setSection(MainSection.SERVERS) }
        return
    }

    val stations = remember(state.activeServerId, state.selectedRadioCategoryId, state.radioSearchQuery, activeServer.radioChannels) {
        vm.getDisplayedRadioStations()
    }
    val pState by vm.player.state.collectAsState()

    if (activeServer.radioChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No radio stations found", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.radioSearchQuery,
                onValueChange = { vm.setRadioSearch(it) },
                placeholder = { Text(Loc.t("Search radio...", lang), color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Radio, contentDescription = null, tint = TurqBright) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RoyalGold,
                    unfocusedBorderColor = NavyBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier.weight(1f).height(52.dp)
            )
            if (state.radioSearchQuery.isNotEmpty()) {
                TvActionButton(
                    text = Loc.t("Clear", lang),
                    icon = Icons.Default.Close,
                    accentColor = NavySurface,
                    onClick = { vm.setRadioSearch("") }
                )
            }
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Left: Radio Country/Category Column (instant focus-switch!)
            LazyColumn(
                modifier = Modifier
                    .width(200.dp)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item(key = "rad_all") {
                    TvFocusCardStateful(
                        onClick = { vm.selectRadioCategory("*") },
                        onFocused = { vm.selectRadioCategory("*") },
                        selected = state.selectedRadioCategoryId == "*",
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        TvMarqueeText(
                            text = "${Loc.t("All Stations", lang)} (${activeServer.radioChannels.size})",
                            isFocused = focused,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
                itemsIndexed(activeServer.radioCategories, key = { idx, c -> "${idx}_${c.id}" }) { _, cat ->
                    TvFocusCardStateful(
                        onClick = { vm.selectRadioCategory(cat.id) },
                        onFocused = { vm.selectRadioCategory(cat.id) },
                        selected = state.selectedRadioCategoryId == cat.id,
                        modifier = Modifier.fillMaxWidth()
                    ) { focused ->
                        TvMarqueeText(
                            text = cat.name,
                            isFocused = focused,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            // Middle: Stations list
            Column(
                modifier = Modifier
                    .weight(1.2f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.dp, NavyBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${stations.size} ${Loc.t("Radio Stations", lang)}",
                    color = RoyalGoldLight,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(stations, key = { idx, st -> "${idx}_${st.uniqueKey}" }) { _, station ->
                        val isPlaying = state.playingRadioStation?.uniqueKey == station.uniqueKey
                        val isFav = station.uniqueKey in state.favorites
                        TvFocusCardStateful(
                            onClick = { vm.playRadioStation(station) },
                            selected = isPlaying,
                            modifier = Modifier.fillMaxWidth()
                        ) { focused ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.GraphicEq else Icons.Default.Radio,
                                    contentDescription = null,
                                    tint = if (isPlaying) RoyalGold else TurqBright,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    TvMarqueeText(
                                        text = station.name,
                                        isFocused = focused,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(station.categoryName, color = TextMuted, fontSize = 11.sp)
                                }
                                if (isFav) Text("★", color = RoyalGold, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }

            // Right: Radio Now Playing Card
            val playing = state.playingRadioStation
            Column(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .background(NavyPanel, RoundedCornerShape(12.dp))
                    .border(1.5.dp, RoyalGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(116.dp)
                        .clip(CircleShape)
                        .background(NavySurface)
                        .border(2.dp, if (playing != null) RoyalGold else NavyBorder, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (!playing?.logoUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = playing?.logoUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(84.dp)
                        )
                    } else {
                        Icon(
                            imageVector = if (playing != null) Icons.Default.GraphicEq else Icons.Default.Radio,
                            contentDescription = null,
                            tint = if (playing != null) RoyalGold else TextMuted,
                            modifier = Modifier.size(54.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                if (playing != null) {
                    Text(
                        text = if (pState.isBuffering) Loc.t("Loading...", lang) else "● ${Loc.t("Now Playing", lang)}",
                        color = TurqBright,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = playing.name,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = playing.categoryName,
                        color = RoyalGoldLight,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionButton(
                            text = Loc.t("Stop", lang),
                            icon = Icons.Default.Stop,
                            accentColor = DangerRed,
                            onClick = { vm.stopRadio() }
                        )
                        TvActionButton(
                            text = if (playing.uniqueKey in state.favorites) "★" else "☆",
                            accentColor = NavySurface,
                            onClick = { vm.toggleFavorite(playing) }
                        )
                    }
                } else {
                    Text(
                        text = Loc.t("Radio", lang),
                        color = TextSecondary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

// ==================== 6. FAVORITES WORKSPACE ====================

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
        itemsIndexed(favChannels, key = { idx, ch -> "${idx}_${ch.uniqueKey}" }) { _, ch ->
            TvFocusCardStateful(
                onClick = {
                    if (ch.isRadio) {
                        vm.setSection(MainSection.RADIO)
                        vm.playRadioStation(ch)
                    } else {
                        vm.playChannel(ch, goFullscreen = true)
                    }
                },
                onLongClick = { if (!ch.isRadio) vm.openChannelContextMenu(ch) },
                modifier = Modifier.fillMaxWidth()
            ) { focused ->
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(if (ch.isRadio) "📻" else "★", color = RoyalGold, fontSize = 18.sp)
                    Column(modifier = Modifier.weight(1f)) {
                        TvMarqueeText(
                            text = ch.name,
                            isFocused = focused,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(ch.categoryName, color = TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright)
                }
            }
        }
    }
}


// ==================== 6B. HISTORY / RECENT CHANNELS WORKSPACE (v2.0) ====================

@Composable
private fun HistoryWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    val recentChannels = remember(state.recentChannelKeys, state.servers) { vm.getRecentChannels() }

    if (recentChannels.isEmpty()) {
        EmptyStatePrompt(Loc.t("No recent channels", lang), Loc.t("Live TV", lang)) {
            vm.setSection(MainSection.LIVE_TV)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${Loc.t("Recent Channels", lang)} (${recentChannels.size})",
                color = RoyalGoldLight,
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold
            )
            if (state.previousChannelKey != null) {
                TvActionButton(
                    text = Loc.t("Previous Channel", lang),
                    icon = Icons.Default.History,
                    accentColor = TurqAccent,
                    onClick = { vm.switchToPreviousChannel() }
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 230.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(recentChannels, key = { idx, ch -> "hist_${idx}_${ch.uniqueKey}" }) { _, ch ->
                TvFocusCardStateful(
                    onClick = { vm.playChannel(ch, goFullscreen = true) },
                    onLongClick = { vm.openChannelContextMenu(ch) },
                    modifier = Modifier.fillMaxWidth()
                ) { focused ->
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            TvMarqueeText(
                                text = ch.name,
                                isFocused = focused,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            Text(ch.categoryName, color = TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = TurqBright)
                    }
                }
            }
        }
    }
}

// ==================== 7. RECORDINGS WORKSPACE ====================

@Composable
private fun RecordingsWorkspace(
    vm: AppViewModel,
    recState: ActiveRecordingState,
    files: List<RecordingFileItem>,
    lang: String
) {
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (recState.isRecording) {
            val mb = String.format(Locale.US, "%.1f MB", recState.bytesWritten / (1024.0 * 1024.0))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DangerRed.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .border(1.5.dp, DangerRed, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("● ${Loc.t("Recording...", lang)}", color = Color(0xFFFECACA), fontWeight = FontWeight.Black, fontSize = 14.sp)
                    Text("${recState.channelName}  ·  $mb", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                TvActionButton(
                    text = Loc.t("Stop Recording", lang),
                    icon = Icons.Default.Stop,
                    accentColor = DangerRed,
                    onClick = { vm.stopRecording() }
                )
            }
        }

        val schedList = vm.ui.collectAsState().value.scheduledRecordings
        val remList = vm.ui.collectAsState().value.reminders
        if (schedList.isNotEmpty() || remList.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(schedList, key = { idx, s -> "sch_${idx}_${s.id}" }) { _, s ->
                    TvActionButton(
                        text = "⏺ ${s.programTitle.take(18)} (${dateFmt.format(Date(s.startUtcMs))}) ✕",
                        accentColor = DangerRed.copy(alpha = 0.75f),
                        onClick = { vm.cancelScheduledRecording(s.id) }
                    )
                }
                itemsIndexed(remList, key = { idx, r -> "rem_${idx}_${r.id}" }) { _, r ->
                    TvActionButton(
                        text = "🔔 ${r.programTitle.take(18)} (${dateFmt.format(Date(r.startUtcMs))}) ✕",
                        accentColor = TurqAccent,
                        onClick = { vm.cancelReminder(r.id) }
                    )
                }
            }
        }

        if (files.isEmpty()) {
            EmptyStatePrompt(Loc.t("No recordings yet", lang), Loc.t("Live TV", lang)) {
                vm.setSection(MainSection.LIVE_TV)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(files, key = { idx, item -> "${idx}_${item.filePath}" }) { _, item ->
                    val mb = String.format(Locale.US, "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(1.dp, NavyBorder.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Default.Movie, contentDescription = null, tint = RoyalGold, modifier = Modifier.size(28.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.channelName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text("${dateFmt.format(Date(item.lastModifiedMs))}  ·  $mb", color = TextMuted, fontSize = 12.sp)
                        }
                        TvActionButton(
                            text = Loc.t("Play Recording", lang),
                            icon = Icons.Default.PlayArrow,
                            accentColor = RoyalGold,
                            contentColor = NavyDeep,
                            onClick = { vm.playRecording(item) }
                        )
                        TvActionButton(
                            text = Loc.t("Delete", lang),
                            icon = Icons.Default.Delete,
                            accentColor = DangerRed.copy(alpha = 0.8f),
                            onClick = { vm.deleteRecording(item) }
                        )
                    }
                }
            }
        }
    }
}

// ==================== 8. SERVERS MANAGER WORKSPACE ====================

@Composable
private fun ServersWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                text = Loc.t("Add Server", lang),
                icon = Icons.Default.Add,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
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
                Text(Loc.t("No servers configured", lang), color = TextSecondary, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(state.servers, key = { idx, st -> "${idx}_${st.profile.id}" }) { _, st ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NavyPanel, RoundedCornerShape(14.dp))
                            .border(
                                1.4.dp,
                                if (st.connected) TurqBright.copy(alpha = 0.85f) else NavyBorder,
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
                                    color = if (st.connected) TurqBright else TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                            if (st.busy) {
                                val pct = (st.connectProgress.coerceIn(0.05f, 1.0f) * 100).toInt()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("$pct%", color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                    CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                }
                            }
                        }
                        if (st.busy) {
                            LinearProgressIndicator(
                                progress = { st.connectProgress.coerceIn(0.05f, 1.0f) },
                                color = RoyalGold,
                                trackColor = NavyDeep,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!st.connected) {
                                TvActionButton(
                                    text = Loc.t("Connect", lang),
                                    icon = Icons.Default.Link,
                                    accentColor = TurqAccent,
                                    enabled = !st.busy,
                                    onClick = { vm.connectServer(st.profile.id, autoOpenLastChannel = true) }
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
                                accentColor = DangerRed.copy(alpha = 0.8f),
                                onClick = { vm.deleteServer(st.profile.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== 9. SETTINGS, EPG SYNC & APK AUTO-UPDATER ====================

@Composable
private fun SettingsWorkspace(vm: AppViewModel, state: AppUiState) {
    val lang = state.language
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsCard(title = Loc.t("Themes", lang)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(AppThemePreset.entries, key = { idx, p -> "${idx}_${p.id}" }) { _, preset ->
                    val isSel = preset.id.equals(state.themeId, ignoreCase = true)
                    TvActionButton(
                        text = preset.displayTitle(lang),
                        icon = Icons.Default.Palette,
                        accentColor = if (isSel) RoyalGold else NavySurface,
                        contentColor = if (isSel) NavyDeep else Color.White,
                        onClick = { vm.setTheme(preset.id) }
                    )
                }
            }
        }

        SettingsCard(title = Loc.t("Language", lang)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = "English",
                    icon = Icons.Default.Language,
                    accentColor = if (lang == "en") RoyalGold else NavySurface,
                    contentColor = if (lang == "en") NavyDeep else Color.White,
                    onClick = { vm.setLanguage("en") }
                )
                TvActionButton(
                    text = "עברית",
                    icon = Icons.Default.Language,
                    accentColor = if (lang == "he") RoyalGold else NavySurface,
                    contentColor = if (lang == "he") NavyDeep else Color.White,
                    onClick = { vm.setLanguage("he") }
                )
            }
        }

        // Sleep Timer Card (v2.0)
        SettingsCard(
            title = Loc.t("Sleep Timer", lang) + if (state.sleepTimerRemainingMin > 0) " · ${state.sleepTimerRemainingMin} ${Loc.t("min", lang)}" else ""
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = listOf(0, 15, 30, 45, 60, 90, 120)
                itemsIndexed(options, key = { _, m -> "st_$m" }) { _, mins ->
                    val isSel = (mins == 0 && state.sleepTimerRemainingMin == 0) ||
                        (mins > 0 && state.sleepTimerRemainingMin in (mins - 5)..mins)
                    TvActionButton(
                        text = if (mins == 0) Loc.t("Off", lang) else "$mins ${Loc.t("min", lang)}",
                        accentColor = if (isSel) RoyalGold else NavySurface,
                        contentColor = if (isSel) NavyDeep else Color.White,
                        onClick = { vm.setSleepTimerMinutes(mins) }
                    )
                }
            }
        }

        // Advanced Player Settings Card (v2.0: AFR, Buffer, Decoder, Tunneling, Passthrough, Audio Offset, Global UA)
        SettingsCard(title = Loc.t("Player Settings", lang)) {
            val s = state.appSettings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Buffer Size", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf("small" to Loc.t("Small", lang), "medium" to Loc.t("Medium", lang), "large" to Loc.t("Large", lang)).forEach { (id, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (s.bufferSize == id) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(bufferSize = id) } }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Decoder", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf("hardware" to Loc.t("Hardware", lang), "software" to Loc.t("Software", lang)).forEach { (id, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (s.decoderMode == id) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(decoderMode = id) } }
                    )
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "ps_afr") {
                    TvActionButton(
                        text = (if (s.enableAfr) "✓ " else "") + Loc.t("Auto Frame Rate (AFR)", lang),
                        accentColor = if (s.enableAfr) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(enableAfr = !it.enableAfr) } }
                    )
                }
                item(key = "ps_tun") {
                    TvActionButton(
                        text = (if (s.enableTunneling) "✓ " else "") + Loc.t("Tunneling", lang),
                        accentColor = if (s.enableTunneling) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(enableTunneling = !it.enableTunneling) } }
                    )
                }
                item(key = "ps_pass") {
                    TvActionButton(
                        text = (if (s.enableAudioPassthrough) "✓ " else "") + Loc.t("Audio Passthrough", lang),
                        accentColor = if (s.enableAudioPassthrough) TurqAccent else NavySurface,
                        onClick = { vm.updatePlayerSettings { it.copy(enableAudioPassthrough = !it.enableAudioPassthrough) } }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Audio Offset", lang)}: ${s.audioOffsetMs} ms", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                TvActionButton(text = "-50ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = (it.audioOffsetMs - 50).coerceAtLeast(-2000)) } })
                TvActionButton(text = "0ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = 0) } })
                TvActionButton(text = "+50ms", accentColor = NavySurface, onClick = { vm.updatePlayerSettings { it.copy(audioOffsetMs = (it.audioOffsetMs + 50).coerceAtMost(2000)) } })
            }
        }

        // Parental Controls Card (v2.0)
        SettingsCard(title = Loc.t("Parental Controls", lang)) {
            val s = state.appSettings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvActionButton(
                    text = if (s.parentalPin.isEmpty()) Loc.t("Set PIN", lang) else "${Loc.t("Set PIN", lang)} (✓)",
                    icon = Icons.Default.Lock,
                    accentColor = if (s.parentalPin.isNotEmpty()) TurqAccent else NavySurface,
                    onClick = { vm.openSetPinDialog() }
                )
                if (s.parentalPin.isNotEmpty()) {
                    TvActionButton(
                        text = (if (s.parentalLockVod) "✓ " else "") + Loc.t("Lock VOD & Series", lang),
                        accentColor = if (s.parentalLockVod) RoyalGold else NavySurface,
                        contentColor = if (s.parentalLockVod) NavyDeep else Color.White,
                        onClick = { vm.updatePlayerSettings { it.copy(parentalLockVod = !it.parentalLockVod) } }
                    )
                    TvActionButton(
                        text = (if (s.parentalLockSettings) "✓ " else "") + Loc.t("Lock Settings", lang),
                        accentColor = if (s.parentalLockSettings) RoyalGold else NavySurface,
                        contentColor = if (s.parentalLockSettings) NavyDeep else Color.White,
                        onClick = { vm.updatePlayerSettings { it.copy(parentalLockSettings = !it.parentalLockSettings) } }
                    )
                    TvActionButton(
                        text = Loc.t("Clear PIN", lang),
                        accentColor = DangerRed.copy(alpha = 0.8f),
                        onClick = { vm.clearParentalPin() }
                    )
                }
            }
        }

        // Backup & Restore Card (v2.0)
        SettingsCard(title = Loc.t("Backup & Restore", lang)) {
            if (state.backupMessage.isNotBlank()) {
                Text(state.backupMessage, color = RoyalGoldLight, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = Loc.t("Create Backup", lang),
                    icon = Icons.Default.Backup,
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    onClick = { vm.createBackup() }
                )
                TvActionButton(
                    text = Loc.t("Restore Latest Backup", lang),
                    icon = Icons.Default.Restore,
                    accentColor = TurqAccent,
                    onClick = { vm.restoreLatestBackup() }
                )
            }
        }

        // System, Boot, Remote Mapping & Recording Folder Card (v2.1)
        SettingsCard(title = Loc.t("Remote Control Mapping", lang)) {
            val s = state.appSettings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TvActionButton(
                    text = (if (s.autoStartOnBoot) "✓ " else "") + Loc.t("Auto-start on Boot", lang),
                    accentColor = if (s.autoStartOnBoot) TurqAccent else NavySurface,
                    onClick = { vm.updatePlayerSettings { it.copy(autoStartOnBoot = !it.autoStartOnBoot) } }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Loc.t("Right Button (Fullscreen)", lang)}:", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                listOf(
                    "previous_channel" to Loc.t("Previous Channel", lang),
                    "epg_info" to Loc.t("EPG Info Banner", lang),
                    "pip" to Loc.t("PiP", lang)
                ).forEach { (id, lbl) ->
                    TvActionButton(
                        text = lbl,
                        accentColor = if (s.remoteRightAction == id) RoyalGold else NavySurface,
                        contentColor = if (s.remoteRightAction == id) NavyDeep else Color.White,
                        onClick = { vm.updatePlayerSettings { it.copy(remoteRightAction = id) } }
                    )
                }
            }
            var recPathInput by remember(s.recordingFolderPath) { mutableStateOf(s.recordingFolderPath) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = recPathInput,
                    onValueChange = { recPathInput = it },
                    placeholder = { Text(Loc.t("Default Storage", lang) + " (/storage/...)", color = TextMuted, fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(50.dp)
                )
                TvActionButton(
                    text = Loc.t("Save", lang),
                    accentColor = TurqAccent,
                    onClick = { vm.setRecordingFolderPath(recPathInput) }
                )
            }
        }

        SettingsCard(title = Loc.t("EPG Sync", lang)) {
            Text(state.epgStatus, color = TurqBright, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TvActionButton(
                    text = Loc.t("Sync EPG Now", lang),
                    icon = Icons.Default.Sync,
                    accentColor = TurqAccent,
                    onClick = { vm.syncEpg(force = true) }
                )
                val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId }
                if (activeSrv != null) {
                    Text("${Loc.t("EPG Offset", lang)}: ${activeSrv.profile.epgOffsetMinutes}m", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    TvActionButton(text = "-30m", accentColor = NavySurface, onClick = { vm.adjustServerEpgOffset(activeSrv.profile.id, -30) })
                    TvActionButton(text = "+30m", accentColor = NavySurface, onClick = { vm.adjustServerEpgOffset(activeSrv.profile.id, +30) })
                }
            }
            var customXmlUrl by remember { mutableStateOf("") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = customXmlUrl,
                    onValueChange = { customXmlUrl = it },
                    placeholder = { Text(Loc.t("Add Custom XMLTV URL", lang), color = TextMuted, fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = RoyalGold,
                        unfocusedBorderColor = NavyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.weight(1f).height(50.dp)
                )
                TvActionButton(
                    text = Loc.t("Add", lang),
                    accentColor = RoyalGold,
                    contentColor = NavyDeep,
                    enabled = customXmlUrl.trim().startsWith("http", ignoreCase = true),
                    onClick = {
                        vm.addCustomXmltvUrl(customXmlUrl)
                        customXmlUrl = ""
                    }
                )
            }
        }

        SettingsCard(title = "${Loc.t("Check for Updates", lang)} · v${BuildConfig.VERSION_NAME}") {
            if (state.updateMessage.isNotBlank()) {
                Text(state.updateMessage, color = RoyalGoldLight, fontSize = 13.sp)
            }
            if (state.updateDownloadPct != null) {
                LinearProgressIndicator(
                    progress = { (state.updateDownloadPct / 100f).coerceIn(0f, 1f) },
                    color = RoyalGold,
                    trackColor = NavyDeep,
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
                        contentColor = NavyDeep,
                        enabled = state.updateDownloadPct == null,
                        onClick = { vm.downloadAndInstallApkUpdate() }
                    )
                }
            }
        }

        SettingsCard(title = "Android TV Remote") {
            Text(Loc.t("Remote Tip", lang), color = TextSecondary, fontSize = 13.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(NavyPanel, RoundedCornerShape(14.dp))
            .border(1.dp, NavyBorder.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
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
            Text(message, color = TextSecondary, fontSize = 15.sp)
            TvActionButton(
                text = buttonText,
                accentColor = RoyalGold,
                contentColor = NavyDeep,
                onClick = onClick
            )
        }
    }
}
