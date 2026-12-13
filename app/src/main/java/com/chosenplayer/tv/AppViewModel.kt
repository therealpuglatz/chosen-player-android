package com.chosenplayer.tv

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.chosenplayer.tv.epg.EpgEngine
import com.chosenplayer.tv.media.ImdbService
import com.chosenplayer.tv.media.SubtitleService
import com.chosenplayer.tv.model.*
import com.chosenplayer.tv.player.ChosenExoPlayer
import com.chosenplayer.tv.player.StreamRecorder
import com.chosenplayer.tv.sources.*
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.storage.SecretStore
import com.chosenplayer.tv.ui.theme.applyAppThemePreset
import com.chosenplayer.tv.updates.ApkUpdateService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class MainSection {
    LIVE_TV,
    LIVE_SPORTS,
    VOD,
    SERIES,
    RADIO,
    FAVORITES,
    RECORDINGS,
    SERVERS,
    SETTINGS
}

data class SportsGuideRow(
    val serverId: String,
    val serverName: String,
    val channel: ChannelItem,
    val current: EpgProgram?,
    val next: EpgProgram?,
    val sourceLabel: String,
    val offsetMinutes: Int
)

data class AppUiState(
    val showSplash: Boolean = true,
    val showExitDialog: Boolean = false,
    val showThemesDialog: Boolean = false,
    val themeId: String = "coronation",
    val section: MainSection = MainSection.LIVE_TV,
    val language: String = "en",
    val statusBanner: String = "",
    val epgStatus: String = "EPG: ...",
    val epgRevision: Int = 0,
    val servers: List<RuntimeServerState> = emptyList(),
    val activeServerId: String? = null,
    val selectedCategoryId: String = "*",
    val categorySwitchNonce: Int = 0,
    val liveSearchQuery: String = "",
    val liveSearchEpgHits: Map<String, EpgProgram> = emptyMap(),
    val liveSearchingEpg: Boolean = false,
    val selectedChannel: ChannelItem? = null,
    val previewingChannelKey: String? = null,
    val favorites: Set<String> = emptySet(),
    val isFullscreen: Boolean = false,
    val fullscreenExitNonce: Int = 0,
    val zapNonce: Int = 0,
    val autoConnectingOnStartup: Boolean = false,
    // Channel long-press context menu
    val contextMenuChannel: ChannelItem? = null,
    // Radio
    val selectedRadioCategoryId: String = "*",
    val radioSearchQuery: String = "",
    val playingRadioStation: ChannelItem? = null,
    // Live Sports
    val sportsRows: List<SportsGuideRow> = emptyList(),
    val sportsLoading: Boolean = false,
    val sportsOnlyWithEpg: Boolean = true,
    val sportsQuery: String = "",
    // Currently playing VOD / Series Episode tracking (for exact subtitle season/episode lookup!)
    val playingMediaKind: String = "",
    val playingVod: VodItem? = null,
    val playingSeries: SeriesItem? = null,
    val playingEpisode: EpisodeItem? = null,
    // VOD & Series + Autocomplete Suggestions
    val vodItems: List<VodItem> = emptyList(),
    val vodSuggestions: List<VodItem> = emptyList(),
    val vodSearching: Boolean = false,
    val vodCategoryId: String = "*",
    val vodSearchQuery: String = "",
    val vodLoading: Boolean = false,
    val selectedVod: VodItem? = null,
    val vodDetailsItem: VodItem? = null,
    val seriesItems: List<SeriesItem> = emptyList(),
    val seriesSuggestions: List<SeriesItem> = emptyList(),
    val seriesSearching: Boolean = false,
    val seriesCategoryId: String = "*",
    val seriesSearchQuery: String = "",
    val seriesLoading: Boolean = false,
    val selectedSeries: SeriesItem? = null,
    val seriesDetailsItem: SeriesItem? = null,
    val seasonsLoading: Boolean = false,
    val episodesLoading: Boolean = false,
    val seasons: List<SeasonItem> = emptyList(),
    val selectedSeason: SeasonItem? = null,
    val episodes: List<EpisodeItem> = emptyList(),
    val selectedImdbForKey: String = "",
    val selectedImdb: ImdbMeta? = null,
    val imdbLoading: Boolean = false,
    // Subtitles
    val showSubtitlesDialog: Boolean = false,
    val subtitleHeaderContext: String = "",
    val subtitleResults: List<SubtitleItem> = emptyList(),
    val subtitlesLoading: Boolean = false,
    val subtitleMessage: String = "",
    // Catchup
    val showCatchupDialog: Boolean = false,
    val catchupLoading: Boolean = false,
    val catchupChannel: ChannelItem? = null,
    val catchupPrograms: List<EpgProgram> = emptyList(),
    // Server Editor Dialog
    val editingServer: ServerProfile? = null,
    val showServerDialog: Boolean = false,
    // Updates
    val updateInfo: UpdateReleaseInfo? = null,
    val updateChecking: Boolean = false,
    val updateDownloadPct: Int? = null,
    val updateMessage: String = ""
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val storage = AppStorage(app)
    val epgEngine = EpgEngine(storage)
    val imdbService = ImdbService(storage)
    val subtitleService = SubtitleService(app.filesDir)
    val player = ChosenExoPlayer(app)
    val recorder = StreamRecorder(app, viewModelScope)

    private val providers = HashMap<String, SourceProvider>()
    private val _ui = MutableStateFlow(AppUiState())
    val ui: StateFlow<AppUiState> = _ui

    private var imdbJob: Job? = null
    private var focusEpgJob: Job? = null
    private var seriesLoadJob: Job? = null
    private var playbackJob: Job? = null
    private var vodSuggestJob: Job? = null
    private var seriesSuggestJob: Job? = null
    private var liveEpgSearchJob: Job? = null
    private var pendingStartupChannel: Pair<ChannelItem, Boolean>? = null
    private var activeLiveList: List<ChannelItem> = emptyList()

    init {
        var settings = storage.loadSettings()
        if (!settings.languageChosenByUser && settings.language != "en") {
            settings = settings.copy(language = "en")
            storage.saveSettings(settings)
        }
        val savedServers = storage.loadServers()
        val favs = storage.loadFavorites()

        val startupServerId = settings.lastServerId
            .takeIf { it.isNotBlank() && savedServers.any { s -> s.id == it } }

        applyAppThemePreset(settings.themeId)
        _ui.value = _ui.value.copy(
            themeId = settings.themeId,
            language = settings.language,
            favorites = favs,
            servers = savedServers.map { RuntimeServerState(profile = it, statusText = "Offline") },
            activeServerId = startupServerId ?: savedServers.firstOrNull()?.id,
            section = if (startupServerId == null) MainSection.SERVERS else MainSection.LIVE_TV,
            autoConnectingOnStartup = startupServerId != null
        )

        if (startupServerId != null) {
            connectServer(startupServerId, autoOpenLastChannel = true)
        }

        viewModelScope.launch {
            while (true) {
                delay(1000)
                player.pollProgress()
            }
        }

        viewModelScope.launch {
            delay(1500)
            if (settings.autoSyncEpg) syncEpg(false)
        }
        viewModelScope.launch {
            delay(4000)
            checkForUpdates(silent = true)
        }
    }

    fun dismissSplash() {
        if (!_ui.value.showSplash) return
        _ui.value = _ui.value.copy(showSplash = false)
        val pending = pendingStartupChannel
        pendingStartupChannel = null
        if (pending != null) {
            playChannel(pending.first, goFullscreen = pending.second)
        }
    }

    fun requestExitDialog() {
        if (_ui.value.showSplash) return
        _ui.value = _ui.value.copy(showExitDialog = true)
    }

    fun dismissExitDialog() {
        _ui.value = _ui.value.copy(showExitDialog = false)
    }

    fun openThemesDialog() {
        _ui.value = _ui.value.copy(showThemesDialog = true)
    }

    fun closeThemesDialog() {
        _ui.value = _ui.value.copy(showThemesDialog = false)
    }

    fun setTheme(themeId: String) {
        applyAppThemePreset(themeId)
        val cur = storage.loadSettings()
        storage.saveSettings(cur.copy(themeId = themeId))
        _ui.value = _ui.value.copy(themeId = themeId)
    }

    fun setSection(sec: MainSection) {
        if (sec != MainSection.LIVE_TV && !_ui.value.isFullscreen && _ui.value.previewingChannelKey != null) {
            playbackJob?.cancel()
            player.stop()
            _ui.value = _ui.value.copy(previewingChannelKey = null)
        }
        if (sec != MainSection.RADIO && _ui.value.playingRadioStation != null) {
            playbackJob?.cancel()
            player.stop()
            _ui.value = _ui.value.copy(playingRadioStation = null)
        }
        _ui.value = _ui.value.copy(section = sec)
        when (sec) {
            MainSection.LIVE_SPORTS -> refreshSportsGuide()
            MainSection.VOD -> if (_ui.value.vodItems.isEmpty()) loadVod(categoryId = _ui.value.vodCategoryId)
            MainSection.SERIES -> if (_ui.value.seriesItems.isEmpty()) loadSeries(categoryId = _ui.value.seriesCategoryId)
            MainSection.RECORDINGS -> recorder.refreshFiles()
            else -> {}
        }
    }

    fun setLanguage(lang: String) {
        val norm = if (lang.equals("he", true)) "he" else "en"
        val cur = storage.loadSettings()
        storage.saveSettings(cur.copy(language = norm, languageChosenByUser = true))
        _ui.value = _ui.value.copy(language = norm)
    }

    fun setFullscreen(fs: Boolean) {
        val exiting = !fs && _ui.value.isFullscreen
        if (exiting && (_ui.value.section != MainSection.LIVE_TV || !player.state.value.isLive)) {
            playbackJob?.cancel()
            player.stop()
        }
        _ui.value = _ui.value.copy(
            isFullscreen = fs,
            fullscreenExitNonce = if (exiting) _ui.value.fullscreenExitNonce + 1 else _ui.value.fullscreenExitNonce
        )
    }

    // ==================== SERVERS ====================

    fun openAddServer() {
        _ui.value = _ui.value.copy(editingServer = null, showServerDialog = true)
    }

    fun openEditServer(profile: ServerProfile) {
        _ui.value = _ui.value.copy(editingServer = profile, showServerDialog = true)
    }

    fun closeServerDialog() {
        _ui.value = _ui.value.copy(showServerDialog = false, editingServer = null)
    }

    fun saveServer(
        existingId: String?,
        name: String,
        type: SourceType,
        url: String,
        username: String,
        passwordPlain: String,
        macPlain: String,
        customEpgUrl: String
    ) {
        try {
            var cleanUrl = url.trim().replace("\n", "").replace("\r", "")
            if (cleanUrl.isNotEmpty() && !cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
                cleanUrl = "http://$cleanUrl"
            }

            val current = _ui.value.servers.map { it.profile }.toMutableList()
            val prev = existingId?.let { id -> current.firstOrNull { it.id == id } }
            val profile = ServerProfile(
                id = prev?.id ?: ServerProfile().id,
                name = name.trim().ifEmpty { "My IPTV" },
                type = type,
                url = cleanUrl,
                username = username.trim(),
                protectedMac = if (macPlain.isNotBlank()) SecretStore.protect(macPlain.trim()) else (prev?.protectedMac ?: ""),
                protectedPassword = if (passwordPlain.isNotBlank()) SecretStore.protect(passwordPlain.trim()) else (prev?.protectedPassword ?: ""),
                customEpgUrl = customEpgUrl.trim(),
                epgOffsetMinutes = prev?.epgOffsetMinutes ?: 0
            )
            val idx = current.indexOfFirst { it.id == profile.id }
            if (idx >= 0) current[idx] = profile else current.add(profile)
            storage.saveServers(current)

            val updatedStates = _ui.value.servers.toMutableList()
            val sIdx = updatedStates.indexOfFirst { it.profile.id == profile.id }
            if (sIdx >= 0) updatedStates[sIdx] = updatedStates[sIdx].copy(profile = profile)
            else updatedStates.add(RuntimeServerState(profile = profile, statusText = "Offline"))

            _ui.value = _ui.value.copy(
                servers = updatedStates,
                activeServerId = profile.id,
                showServerDialog = false,
                editingServer = null
            )
            connectServer(profile.id, autoOpenLastChannel = true)
        } catch (t: Throwable) {
            _ui.value = _ui.value.copy(
                showServerDialog = false,
                statusBanner = "Save server error: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    fun deleteServer(serverId: String) {
        providers.remove(serverId)
        val remaining = _ui.value.servers.filterNot { it.profile.id == serverId }
        storage.saveServers(remaining.map { it.profile })
        val cur = storage.loadSettings()
        if (cur.lastServerId == serverId) {
            storage.saveSettings(cur.copy(lastServerId = ""))
        }
        _ui.value = _ui.value.copy(
            servers = remaining,
            activeServerId = if (_ui.value.activeServerId == serverId) remaining.firstOrNull()?.profile?.id else _ui.value.activeServerId
        )
    }

    fun disconnectServer(serverId: String) {
        providers.remove(serverId)
        if (_ui.value.selectedChannel?.serverId == serverId || _ui.value.playingRadioStation?.serverId == serverId) {
            playbackJob?.cancel()
            player.stop()
        }
        updateServerState(serverId) {
            it.copy(
                connected = false,
                busy = false,
                statusText = "Offline",
                liveCategories = emptyList(),
                liveChannels = emptyList(),
                radioCategories = emptyList(),
                radioChannels = emptyList(),
                vodCategories = emptyList(),
                seriesCategories = emptyList()
            )
        }

        val curSettings = storage.loadSettings()
        val anotherOnline = _ui.value.servers.firstOrNull { it.connected && it.profile.id != serverId }?.profile?.id ?: ""
        if (curSettings.lastServerId == serverId || anotherOnline.isEmpty()) {
            storage.saveSettings(curSettings.copy(lastServerId = anotherOnline))
        }

        _ui.value = _ui.value.copy(
            previewingChannelKey = if (_ui.value.selectedChannel?.serverId == serverId) null else _ui.value.previewingChannelKey,
            selectedChannel = if (_ui.value.selectedChannel?.serverId == serverId) null else _ui.value.selectedChannel,
            playingRadioStation = if (_ui.value.playingRadioStation?.serverId == serverId) null else _ui.value.playingRadioStation,
            vodItems = if (_ui.value.activeServerId == serverId) emptyList() else _ui.value.vodItems,
            seriesItems = if (_ui.value.activeServerId == serverId) emptyList() else _ui.value.seriesItems,
            statusBanner = "Disconnected"
        )
    }

    fun connectAllServers() {
        var first = true
        _ui.value.servers.forEach { st ->
            if (!st.connected && !st.busy) {
                connectServer(st.profile.id, autoOpenLastChannel = first)
                first = false
            }
        }
    }

    private fun inferConnectProgress(msg: String): Float {
        val m = msg.lowercase(Locale.ROOT)
        return when {
            m.contains("handshake") || m.contains("authenticating") || m.contains("downloading") -> 0.22f
            m.contains("profile") -> 0.38f
            m.contains("genre") || m.contains("categor") -> 0.55f
            m.contains("channel") || m.contains("parsing") -> 0.78f
            else -> 0.30f
        }
    }

    fun connectServer(serverId: String, autoOpenLastChannel: Boolean = true) {
        val st = _ui.value.servers.firstOrNull { it.profile.id == serverId } ?: return
        if (st.busy) return
        val p = st.profile
        updateServerState(serverId) { it.copy(busy = true, connectProgress = 0.10f, statusText = "Connecting...") }
        _ui.value = _ui.value.copy(statusBanner = "Connecting to ${p.name}...")

        viewModelScope.launch {
            try {
                val provider: SourceProvider = when (p.type) {
                    SourceType.STALKER -> StalkerProvider(p.id, p.url, SecretStore.unprotect(p.protectedMac))
                    SourceType.XTREAM -> XtreamProvider(p.id, p.url, p.username, SecretStore.unprotect(p.protectedPassword))
                    SourceType.M3U -> M3uProvider(p.id, p.url)
                }
                provider.connect { msg ->
                    val pct = inferConnectProgress(msg)
                    updateServerState(serverId) { it.copy(connectProgress = maxOf(it.connectProgress, pct), statusText = msg) }
                    _ui.value = _ui.value.copy(statusBanner = "${p.name}: $msg")
                }

                updateServerState(serverId) { it.copy(connectProgress = 0.86f, statusText = "Finalizing channel list...") }
                val liveCats = provider.getCategories("live")
                val liveChs = provider.getLiveChannels("*")

                providers[serverId] = provider
                updateServerState(serverId) {
                    it.copy(
                        connected = true,
                        busy = false,
                        connectProgress = 1.0f,
                        statusText = "Online (${liveChs.size})",
                        expiryText = provider.expiryText,
                        liveCategories = liveCats,
                        liveChannels = liveChs
                    )
                }

                val curSettings = storage.loadSettings()
                storage.saveSettings(curSettings.copy(lastServerId = serverId))

                val savedCatId = curSettings.lastCategoryByServer[serverId]
                    ?.takeIf { cid -> cid == "*" || liveCats.any { it.id == cid } }
                    ?: "*"
                val savedChId = curSettings.lastChannelByServer[serverId]
                val lastCh = savedChId?.let { id -> liveChs.firstOrNull { it.id == id } }

                _ui.value = _ui.value.copy(
                    activeServerId = serverId,
                    selectedCategoryId = savedCatId,
                    selectedRadioCategoryId = "*",
                    liveSearchQuery = "",
                    liveSearchEpgHits = emptyMap(),
                    liveSearchingEpg = false,
                    selectedChannel = lastCh ?: liveChs.firstOrNull(),
                    vodCategoryId = "*",
                    vodSearchQuery = "",
                    vodItems = emptyList(),
                    vodSuggestions = emptyList(),
                    seriesCategoryId = "*",
                    seriesSearchQuery = "",
                    seriesItems = emptyList(),
                    seriesSuggestions = emptyList(),
                    autoConnectingOnStartup = false,
                    statusBanner = "${p.name}: ${liveChs.size} channels loaded"
                )

                if (autoOpenLastChannel && liveChs.isNotEmpty()) {
                    _ui.value = _ui.value.copy(section = MainSection.LIVE_TV)
                    val targetCh = lastCh ?: liveChs.first()
                    val wantFullscreen = lastCh != null
                    if (_ui.value.showSplash) {
                        pendingStartupChannel = targetCh to wantFullscreen
                    } else {
                        if (!wantFullscreen) selectChannel(targetCh)
                        playChannel(targetCh, goFullscreen = wantFullscreen)
                    }
                }

                // Load VOD categories, Series categories, Radio stations & Bulk Provider EPG asynchronously in background
                // so adding/connecting a server completes 3x-5x faster without ever feeling frozen!
                viewModelScope.launch {
                    val vodCats = runCatching { provider.getCategories("vod") }.getOrDefault(emptyList())
                    val seriesCats = runCatching { provider.getCategories("series") }.getOrDefault(emptyList())
                    if (providers[serverId] === provider) {
                        updateServerState(serverId) {
                            it.copy(
                                vodCategories = if (vodCats.isNotEmpty()) vodCats else it.vodCategories,
                                seriesCategories = if (seriesCats.isNotEmpty()) seriesCats else it.seriesCategories
                            )
                        }
                    }
                    val radioChs = runCatching { provider.getRadioChannels() }.getOrDefault(emptyList())
                    if (radioChs.isNotEmpty() && providers[serverId] === provider) {
                        val radioCats = radioChs
                            .map { it.categoryName.ifBlank { it.countryHint.ifBlank { "Radio" } } }
                            .distinct()
                            .sorted()
                            .map { CategoryInfo(id = it, name = it, mediaType = "radio") }
                        updateServerState(serverId) {
                            it.copy(radioCategories = radioCats, radioChannels = radioChs)
                        }
                    }
                }

                viewModelScope.launch {
                    val bulk = runCatching { provider.fetchBulkProviderEpg() }.getOrDefault(emptyMap())
                    if (bulk.isNotEmpty() && providers[serverId] === provider) {
                        epgEngine.setBulkProviderPrograms(serverId, bulk)
                        _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
                        retriggerLiveEpgSearchIfActive()
                    }
                }
            } catch (t: Throwable) {
                updateServerState(serverId) {
                    it.copy(connected = false, busy = false, connectProgress = 0f, statusText = "Error: ${t.message ?: t.javaClass.simpleName}")
                }
                _ui.value = _ui.value.copy(
                    autoConnectingOnStartup = false,
                    statusBanner = "${p.name}: ${t.message ?: "Connection failed"}"
                )
            }
        }
    }

    private fun updateServerState(serverId: String, transform: (RuntimeServerState) -> RuntimeServerState) {
        val list = _ui.value.servers.map { if (it.profile.id == serverId) transform(it) else it }
        _ui.value = _ui.value.copy(servers = list)
    }

    // Always returns a serverId that is ACTUALLY connected and present in providers!
    private fun resolveConnectedServerId(): String? {
        val cur = _ui.value.activeServerId
        if (cur != null && providers.containsKey(cur) && _ui.value.servers.any { it.profile.id == cur && it.connected }) {
            return cur
        }
        return _ui.value.servers.firstOrNull { it.connected && providers.containsKey(it.profile.id) }?.profile?.id
    }

    // ==================== LIVE TV, INSTANT CATEGORY FOCUS, 2-CLICK PREVIEW/FULLSCREEN ====================

    fun selectActiveServer(serverId: String) {
        val savedCat = storage.loadSettings().lastCategoryByServer[serverId] ?: "*"
        liveEpgSearchJob?.cancel()
        _ui.value = _ui.value.copy(
            activeServerId = serverId,
            selectedCategoryId = savedCat,
            selectedRadioCategoryId = "*",
            liveSearchQuery = "",
            liveSearchEpgHits = emptyMap(),
            liveSearchingEpg = false,
            categorySwitchNonce = _ui.value.categorySwitchNonce + 1,
            vodCategoryId = "*",
            vodSearchQuery = "",
            vodItems = emptyList(),
            vodSuggestions = emptyList(),
            seriesCategoryId = "*",
            seriesSearchQuery = "",
            seriesItems = emptyList(),
            seriesSuggestions = emptyList()
        )
        when (_ui.value.section) {
            MainSection.VOD -> loadVod("*", "")
            MainSection.SERIES -> loadSeries("*", "")
            else -> {}
        }
    }

    // Fix #2: Moving focus onto any category immediately switches displayed channels without pressing OK!
    fun onCategoryFocused(catId: String) {
        if (_ui.value.selectedCategoryId == catId && _ui.value.liveSearchQuery.isBlank()) return
        selectCategory(catId)
    }

    fun selectCategory(catId: String) {
        liveEpgSearchJob?.cancel()
        _ui.value = _ui.value.copy(
            selectedCategoryId = catId,
            liveSearchQuery = "",
            liveSearchEpgHits = emptyMap(),
            liveSearchingEpg = false,
            categorySwitchNonce = _ui.value.categorySwitchNonce + 1
        )
        val srvId = resolveConnectedServerId() ?: return
        val cur = storage.loadSettings()
        val cats = cur.lastCategoryByServer.toMutableMap()
        cats[srvId] = catId
        storage.saveSettings(cur.copy(lastCategoryByServer = cats))
    }

    fun retriggerLiveEpgSearchIfActive() {
        val q = _ui.value.liveSearchQuery.trim()
        if (q.length >= 2) {
            runLiveEpgSearch(q, immediate = true)
        }
    }

    fun setLiveSearch(q: String) {
        val trimmed = q.trim()
        liveEpgSearchJob?.cancel()

        // If user types in the left sidebar Live Search while on another tab, jump straight to Live TV!
        val nextSection = if (trimmed.isNotEmpty() && _ui.value.section != MainSection.LIVE_TV) {
            MainSection.LIVE_TV
        } else {
            _ui.value.section
        }

        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(
                section = nextSection,
                liveSearchQuery = q,
                liveSearchEpgHits = emptyMap(),
                liveSearchingEpg = false
            )
            return
        }

        _ui.value = _ui.value.copy(
            section = nextSection,
            liveSearchQuery = q
        )
        runLiveEpgSearch(trimmed, immediate = false)
    }

    private fun runLiveEpgSearch(trimmed: String, immediate: Boolean) {
        val srv = _ui.value.servers.firstOrNull { it.profile.id == _ui.value.activeServerId && it.connected }
            ?: _ui.value.servers.firstOrNull { it.connected }
        if (srv == null) {
            _ui.value = _ui.value.copy(liveSearchEpgHits = emptyMap(), liveSearchingEpg = false)
            return
        }

        if (epgEngine.loadedSourceCount == 0) {
            syncEpg(force = false)
        }

        val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            _ui.value = _ui.value.copy(liveSearchEpgHits = emptyMap(), liveSearchingEpg = false)
            return
        }

        liveEpgSearchJob?.cancel()
        _ui.value = _ui.value.copy(liveSearchingEpg = true)
        liveEpgSearchJob = viewModelScope.launch {
            try {
                if (!immediate) delay(180)
                val epgHits = withContext(Dispatchers.Default) {
                    epgEngine.findMatchingProgramsForChannels(
                        serverId = srv.profile.id,
                        serverOffsetMinutes = srv.profile.epgOffsetMinutes,
                        channels = srv.liveChannels,
                        tokens = tokens
                    )
                }
                if (_ui.value.liveSearchQuery.trim() == trimmed) {
                    _ui.value = _ui.value.copy(
                        liveSearchEpgHits = epgHits,
                        liveSearchingEpg = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (_ui.value.liveSearchQuery.trim() == trimmed) {
                    _ui.value = _ui.value.copy(liveSearchingEpg = false)
                }
            } finally {
                if (_ui.value.liveSearchQuery.trim() == trimmed && _ui.value.liveSearchingEpg) {
                    _ui.value = _ui.value.copy(liveSearchingEpg = false)
                }
            }
        }
    }

    fun getDisplayedLiveChannels(): List<ChannelItem> {
        val state = _ui.value
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
            ?: return emptyList()

        val q = state.liveSearchQuery.trim()
        val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()

        val baseList = if (tokens.isNotEmpty() || state.selectedCategoryId == "*") {
            activeSrv.liveChannels
        } else {
            activeSrv.liveChannels.filter { it.categoryId == state.selectedCategoryId }
        }

        val filtered = if (tokens.isEmpty()) {
            baseList
        } else {
            val epgHits = state.liveSearchEpgHits
            val now = System.currentTimeMillis() - activeSrv.profile.epgOffsetMinutes * 60_000L
            val matched = ArrayList<Pair<Int, ChannelItem>>()
            for (ch in baseList) {
                val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
                val nameMatch = tokens.all { hay.contains(it) }
                val epgProg = epgHits[ch.uniqueKey]
                if (!nameMatch && epgProg == null) continue

                val rank = when {
                    epgProg != null && epgProg.isLiveAt(now) -> 0
                    nameMatch -> 1
                    epgProg != null && epgProg.startUtcMs > now -> 2
                    else -> 3
                }
                matched.add(rank to ch)
            }
            matched.sortWith(compareBy<Pair<Int, ChannelItem>> { it.first }.thenBy { it.second.name.lowercase(Locale.ROOT) })
            matched.take(500).map { it.second }
        }
        activeLiveList = filtered
        return filtered
    }

    fun getFavoriteChannels(): List<ChannelItem> {
        val favs = _ui.value.favorites
        if (favs.isEmpty()) return emptyList()
        return _ui.value.servers
            .filter { it.connected }
            .flatMap { it.liveChannels + it.radioChannels }
            .distinctBy { it.uniqueKey }
            .filter { it.uniqueKey in favs }
    }

    fun toggleFavorite(channel: ChannelItem) {
        val next = _ui.value.favorites.toMutableSet()
        if (!next.add(channel.uniqueKey)) next.remove(channel.uniqueKey)
        storage.saveFavorites(next)
        _ui.value = _ui.value.copy(favorites = next)
    }

    fun onChannelFocused(channel: ChannelItem) {
        if (_ui.value.selectedChannel?.uniqueKey == channel.uniqueKey) return
        _ui.value = _ui.value.copy(selectedChannel = channel)
        val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
        val offset = srv?.profile?.epgOffsetMinutes ?: 0
        val res = epgEngine.resolve(offset, channel)
        if (res.matchType == "None") {
            val prov = providers[channel.serverId] ?: return
            focusEpgJob?.cancel()
            focusEpgJob = viewModelScope.launch {
                delay(280)
                val shortProgs = runCatching { prov.fetchChannelShortEpg(channel) }.getOrDefault(emptyList())
                if (shortProgs.isNotEmpty()) {
                    epgEngine.setProviderPrograms(channel.serverId, channel.id, shortProgs)
                    _ui.value = _ui.value.copy(epgRevision = _ui.value.epgRevision + 1)
                }
            }
        }
    }

    fun selectChannel(channel: ChannelItem) {
        onChannelFocused(channel)
    }

    fun onChannelClickedInLiveList(channel: ChannelItem, isCompactPhone: Boolean) {
        if (isCompactPhone) {
            playChannel(channel, goFullscreen = true)
            return
        }
        if (_ui.value.previewingChannelKey == channel.uniqueKey) {
            setFullscreen(true)
        } else {
            playChannel(channel, goFullscreen = false)
        }
    }

    fun playChannel(channel: ChannelItem, goFullscreen: Boolean = true) {
        val prov = providers[channel.serverId] ?: return
        _ui.value = _ui.value.copy(
            selectedChannel = channel,
            previewingChannelKey = channel.uniqueKey,
            playingRadioStation = null,
            playingMediaKind = "live",
            playingVod = null,
            playingSeries = null,
            playingEpisode = null,
            isFullscreen = goFullscreen,
            zapNonce = if (goFullscreen) _ui.value.zapNonce + 1 else _ui.value.zapNonce
        )

        val curSettings = storage.loadSettings()
        val chMap = curSettings.lastChannelByServer.toMutableMap().apply { put(channel.serverId, channel.id) }
        val catMap = curSettings.lastCategoryByServer.toMutableMap().apply {
            if (channel.categoryId.isNotBlank()) put(channel.serverId, channel.categoryId)
        }
        storage.saveSettings(
            curSettings.copy(
                lastServerId = channel.serverId,
                lastChannelByServer = chMap,
                lastCategoryByServer = catMap
            )
        )

        val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
        val res = epgEngine.resolve(srv?.profile?.epgOffsetMinutes ?: 0, channel)
        val nowProg = res.programs.firstOrNull {
            it.isLiveAt(System.currentTimeMillis() - res.effectiveOffset(srv?.profile?.epgOffsetMinutes ?: 0) * 60_000L)
        }

        val subtitleText = nowProg?.title ?: channel.categoryName
        playbackJob?.cancel()
        player.prepareLoading(channel.name, subtitleText, isLive = true)
        playbackJob = viewModelScope.launch {
            try {
                val (url, headers) = prov.resolveLiveUrl(channel)
                player.playStream(
                    url = url,
                    headers = headers,
                    title = channel.name,
                    subtitle = subtitleText,
                    isLive = true
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                player.showError("Play error: ${e.message ?: "Failed"}")
                _ui.value = _ui.value.copy(statusBanner = "Play error: ${e.message}")
            }
        }
    }

    fun zapChannel(delta: Int) {
        val cur = _ui.value.selectedChannel ?: return
        val list = activeLiveList.ifEmpty { getDisplayedLiveChannels() }
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.uniqueKey == cur.uniqueKey }
        if (idx < 0) return
        val nextIdx = (idx + delta + list.size) % list.size
        playChannel(list[nextIdx], goFullscreen = _ui.value.isFullscreen)
    }

    // ==================== RADIO WORKSPACE (FIX #4) ====================

    fun selectRadioCategory(catId: String) {
        if (_ui.value.selectedRadioCategoryId == catId && _ui.value.radioSearchQuery.isBlank()) return
        _ui.value = _ui.value.copy(selectedRadioCategoryId = catId, radioSearchQuery = "")
    }

    fun setRadioSearch(q: String) {
        _ui.value = _ui.value.copy(radioSearchQuery = q)
    }

    fun getDisplayedRadioStations(): List<ChannelItem> {
        val state = _ui.value
        val activeSrv = state.servers.firstOrNull { it.profile.id == state.activeServerId && it.connected }
            ?: state.servers.firstOrNull { it.connected }
            ?: return emptyList()

        val q = state.radioSearchQuery.trim()
        val tokens = if (q.isNotEmpty()) q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()
        val base = if (tokens.isNotEmpty() || state.selectedRadioCategoryId == "*") {
            activeSrv.radioChannels
        } else {
            activeSrv.radioChannels.filter { it.categoryId == state.selectedRadioCategoryId }
        }
        return if (tokens.isEmpty()) base else base.filter { ch ->
            val hay = "${ch.name} ${ch.categoryName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }
    }

    fun playRadioStation(station: ChannelItem) {
        val prov = providers[station.serverId] ?: return
        playbackJob?.cancel()
        player.prepareLoading(station.name, station.categoryName, isLive = true)
        _ui.value = _ui.value.copy(
            playingRadioStation = station,
            previewingChannelKey = null,
            statusBanner = "📻 ${station.name}"
        )
        playbackJob = viewModelScope.launch {
            try {
                val (url, headers) = prov.resolveRadioUrl(station)
                player.playStream(
                    url = url,
                    headers = headers,
                    title = station.name,
                    subtitle = station.categoryName,
                    isLive = true
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                player.showError("Radio error: ${e.message ?: "Failed"}")
                _ui.value = _ui.value.copy(statusBanner = "Radio error: ${e.message}")
            }
        }
    }

    fun stopRadio() {
        playbackJob?.cancel()
        player.stop()
        _ui.value = _ui.value.copy(playingRadioStation = null, statusBanner = "Radio stopped")
    }

    // ==================== CHANNEL CONTEXT MENU (LONG-PRESS OK) ====================

    fun openChannelContextMenu(channel: ChannelItem) {
        _ui.value = _ui.value.copy(selectedChannel = channel, contextMenuChannel = channel)
    }

    fun closeChannelContextMenu() {
        _ui.value = _ui.value.copy(contextMenuChannel = null)
    }

    // ==================== CATCHUP ARCHIVE ====================

    fun openCatchupForChannel(channel: ChannelItem) {
        val srv = _ui.value.servers.firstOrNull { it.profile.id == channel.serverId }
        val offset = srv?.profile?.epgOffsetMinutes ?: 0
        val res = epgEngine.resolve(offset, channel)
        val now = System.currentTimeMillis()
        val xmltvPast = res.programs.filter { it.endUtcMs <= now }.sortedByDescending { it.startUtcMs }

        _ui.value = _ui.value.copy(
            contextMenuChannel = null,
            showCatchupDialog = true,
            catchupLoading = true,
            catchupChannel = channel,
            catchupPrograms = xmltvPast
        )

        val prov = providers[channel.serverId]
        if (prov != null) {
            viewModelScope.launch {
                val provPast = runCatching { prov.fetchCatchupPrograms(channel) }.getOrDefault(emptyList())
                val merged = if (provPast.isNotEmpty()) provPast else xmltvPast
                _ui.value = _ui.value.copy(catchupLoading = false, catchupPrograms = merged)
            }
        } else {
            _ui.value = _ui.value.copy(catchupLoading = false)
        }
    }

    fun closeCatchupDialog() {
        _ui.value = _ui.value.copy(showCatchupDialog = false, catchupLoading = false)
    }

    fun playCatchupProgram(channel: ChannelItem, program: EpgProgram) {
        val prov = providers[channel.serverId] ?: return
        val wasPlaying = player.state.value.isPlaying || _ui.value.previewingChannelKey != null
        playbackJob?.cancel()
        player.prepareLoading("${channel.name} · ↺", program.title, isLive = false)
        _ui.value = _ui.value.copy(
            showCatchupDialog = false,
            previewingChannelKey = null,
            playingMediaKind = "catchup",
            playingVod = null,
            playingSeries = null,
            playingEpisode = null,
            isFullscreen = true
        )
        playbackJob = viewModelScope.launch {
            try {
                if (wasPlaying && prov.type == SourceType.STALKER) delay(250)
                val resolved = prov.resolveCatchupUrl(channel, program)
                    ?: throw IllegalStateException("Catchup URL not supported by this server")
                player.playStream(
                    url = resolved.first,
                    headers = resolved.second,
                    title = "${channel.name} · ↺",
                    subtitle = program.title,
                    isLive = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                player.showError("Catchup error: ${e.message ?: "Failed"}")
                _ui.value = _ui.value.copy(statusBanner = "Catchup error: ${e.message}")
            }
        }
    }

    // ==================== LIVE STREAM RECORDING ====================

    fun toggleRecordChannel(channel: ChannelItem) {
        if (recorder.active.value.isRecording && recorder.active.value.channelKey == channel.uniqueKey) {
            stopRecording()
            return
        }
        startRecordingChannel(channel)
    }

    fun startRecordingChannel(channel: ChannelItem) {
        val prov = providers[channel.serverId] ?: return
        _ui.value = _ui.value.copy(contextMenuChannel = null, statusBanner = "Starting recording: ${channel.name}...")
        viewModelScope.launch {
            try {
                val (url, headers) = prov.resolveLiveUrl(channel)
                recorder.startRecording(channel.uniqueKey, channel.name, url, headers)
                _ui.value = _ui.value.copy(statusBanner = "● Recording: ${channel.name}")
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(statusBanner = "Record error: ${e.message}")
            }
        }
    }

    fun stopRecording() {
        recorder.stopRecording()
        _ui.value = _ui.value.copy(contextMenuChannel = null, statusBanner = "Recording saved")
    }

    fun playRecording(item: RecordingFileItem) {
        val file = File(item.filePath)
        if (!file.exists()) {
            recorder.refreshFiles()
            return
        }
        _ui.value = _ui.value.copy(isFullscreen = true)
        player.playLocalFile(file, item.channelName, item.fileName)
    }

    fun deleteRecording(item: RecordingFileItem) {
        recorder.deleteRecording(item.filePath)
    }

    // ==================== LIVE SPORTS GUIDE ====================

    fun setSportsQuery(q: String) {
        _ui.value = _ui.value.copy(sportsQuery = q)
    }

    fun setSportsOnlyWithEpg(v: Boolean) {
        _ui.value = _ui.value.copy(sportsOnlyWithEpg = v)
    }

    fun refreshSportsGuide() {
        _ui.value = _ui.value.copy(sportsLoading = true)
        viewModelScope.launch {
            val rows = withContext(Dispatchers.Default) {
                val now = System.currentTimeMillis()
                val out = ArrayList<SportsGuideRow>()
                for (srv in _ui.value.servers.filter { it.connected }) {
                    val off = srv.profile.epgOffsetMinutes
                    for (ch in srv.liveChannels) {
                        if (!ch.isSports) continue
                        val res = epgEngine.resolve(off, ch)
                        val shift = res.effectiveOffset(off)
                        val check = now - shift * 60_000L
                        val cur = res.programs.firstOrNull { it.isLiveAt(check) }
                        val nxt = res.programs.firstOrNull { it.startUtcMs > check }
                        out.add(SportsGuideRow(srv.profile.id, srv.profile.name, ch, cur, nxt, res.sourceLabel, shift))
                    }
                }
                out.sortWith(compareByDescending<SportsGuideRow> { it.current != null }.thenBy { it.channel.countryHint }.thenBy { it.channel.name })
                out
            }
            val anyWithEpg = rows.any { it.current != null }
            _ui.value = _ui.value.copy(
                sportsRows = rows,
                sportsLoading = false,
                sportsOnlyWithEpg = anyWithEpg
            )
        }
    }

    // ==================== VOD & SERIES + LIVE AUTOCOMPLETE SUGGESTIONS ====================

    private val loadedSeriesCache = HashMap<String, LinkedHashMap<String, SeriesItem>>()
    private val loadedVodCache = HashMap<String, LinkedHashMap<String, VodItem>>()

    private fun cacheSeriesList(serverId: String, items: List<SeriesItem>) {
        if (items.isEmpty()) return
        val map = loadedSeriesCache.getOrPut(serverId) { LinkedHashMap() }
        for (it in items) map[it.uniqueKey] = it
    }

    private fun cacheVodList(serverId: String, items: List<VodItem>) {
        if (items.isEmpty()) return
        val map = loadedVodCache.getOrPut(serverId) { LinkedHashMap() }
        for (it in items) map[it.uniqueKey] = it
    }

    private fun localSeriesMatches(serverId: String, query: String): List<SeriesItem> {
        val qLower = query.trim().lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val pool = loadedSeriesCache[serverId]?.values ?: emptyList()
        return pool.filter { s ->
            val hay = "${s.name} ${s.originalName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.sortedWith(
            compareBy<SeriesItem> {
                val n = it.name.lowercase(Locale.ROOT)
                when {
                    n == qLower -> 0
                    n.startsWith(qLower) -> 1
                    n.contains(qLower) -> 2
                    else -> 3
                }
            }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun localVodMatches(serverId: String, query: String): List<VodItem> {
        val qLower = query.trim().lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val pool = loadedVodCache[serverId]?.values ?: emptyList()
        return pool.filter { v ->
            val hay = "${v.name} ${v.originalName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.sortedWith(
            compareBy<VodItem> {
                val n = it.name.lowercase(Locale.ROOT)
                when {
                    n == qLower -> 0
                    n.startsWith(qLower) -> 1
                    n.contains(qLower) -> 2
                    else -> 3
                }
            }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun onVodSearchQueryChanged(query: String) {
        val trimmed = query.trim()
        vodSuggestJob?.cancel()
        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(vodSearchQuery = query, vodSuggestions = emptyList(), vodSearching = false)
            if (trimmed.isEmpty()) loadVod(_ui.value.vodCategoryId, "")
            return
        }
        val srvId = resolveConnectedServerId() ?: run {
            _ui.value = _ui.value.copy(vodSearchQuery = query)
            return
        }
        val prov = providers[srvId] ?: return
        val instantLocal = localVodMatches(srvId, trimmed)
        _ui.value = _ui.value.copy(
            vodSearchQuery = query,
            vodSearching = true,
            vodSuggestions = instantLocal.take(12),
            vodItems = if (instantLocal.isNotEmpty()) instantLocal else _ui.value.vodItems
        )
        vodSuggestJob = viewModelScope.launch {
            delay(220)
            val remote = runCatching { prov.searchVod(trimmed) }.getOrDefault(emptyList())
            cacheVodList(srvId, remote)
            val merged = (remote + localVodMatches(srvId, trimmed)).distinctBy { it.uniqueKey }
            if (_ui.value.vodSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(
                    vodSearching = false,
                    vodSuggestions = merged.take(12),
                    vodItems = merged
                )
            }
        }
    }

    fun loadVod(categoryId: String = "*", searchQuery: String = "") {
        val srvId = resolveConnectedServerId() ?: return
        val prov = providers[srvId] ?: return
        vodSuggestJob?.cancel()
        val trimmed = searchQuery.trim()
        _ui.value = _ui.value.copy(
            activeServerId = srvId,
            vodLoading = true,
            vodSearching = false,
            vodCategoryId = categoryId,
            vodSearchQuery = searchQuery,
            vodSuggestions = if (trimmed.length < 2) emptyList() else _ui.value.vodSuggestions
        )
        viewModelScope.launch {
            val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId }
            if (srvState != null && srvState.vodCategories.isEmpty()) {
                val fetchedCats = runCatching { prov.getCategories("vod") }.getOrDefault(emptyList())
                if (fetchedCats.isNotEmpty()) {
                    updateServerState(srvId) { it.copy(vodCategories = fetchedCats) }
                }
            }
            val items = runCatching {
                if (trimmed.length >= 2) prov.searchVod(trimmed)
                else prov.getVodItems(categoryId, 1).first
            }.getOrDefault(emptyList()).distinctBy { it.uniqueKey }
            cacheVodList(srvId, items)
            _ui.value = _ui.value.copy(
                vodItems = items,
                vodSuggestions = if (trimmed.length >= 2) items.take(12) else emptyList(),
                vodLoading = false
            )
        }
    }

    fun selectVod(item: VodItem) {
        if (_ui.value.selectedVod?.uniqueKey == item.uniqueKey && _ui.value.selectedImdbForKey == item.uniqueKey && _ui.value.selectedImdb != null) return
        _ui.value = _ui.value.copy(selectedVod = item, selectedImdb = null, selectedImdbForKey = item.uniqueKey, imdbLoading = true)
        imdbJob?.cancel()
        imdbJob = viewModelScope.launch {
            val meta = runCatching { imdbService.lookup(item.originalName.ifBlank { item.name }, isSeries = false) }.getOrNull()
            if (_ui.value.selectedImdbForKey == item.uniqueKey) {
                _ui.value = _ui.value.copy(selectedImdb = meta, imdbLoading = false)
            }
        }
    }

    fun openVodDetails(item: VodItem) {
        _ui.value = _ui.value.copy(vodDetailsItem = item)
        selectVod(item)
    }

    fun closeVodDetails() {
        _ui.value = _ui.value.copy(vodDetailsItem = null)
    }

    fun playVod(item: VodItem) {
        val prov = providers[item.serverId] ?: return
        val wasPlaying = player.state.value.isPlaying || _ui.value.previewingChannelKey != null
        playbackJob?.cancel()
        player.prepareLoading(item.name, item.categoryName, isLive = false)
        _ui.value = _ui.value.copy(
            selectedVod = item,
            vodDetailsItem = null,
            previewingChannelKey = null,
            playingMediaKind = "vod",
            playingVod = item,
            playingSeries = null,
            playingEpisode = null,
            isFullscreen = true,
            statusBanner = "Loading ${item.name}..."
        )
        playbackJob = viewModelScope.launch {
            try {
                if (wasPlaying && prov.type == SourceType.STALKER) delay(300)
                val (url, headers) = prov.resolveVodUrl(item)
                player.playStream(url, headers, item.name, item.categoryName, isLive = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                player.showError("VOD error: ${e.message ?: "Unable to resolve movie link"}")
                _ui.value = _ui.value.copy(statusBanner = "VOD error: ${e.message}")
            }
        }
    }

    fun onSeriesSearchQueryChanged(query: String) {
        val trimmed = query.trim()
        seriesSuggestJob?.cancel()
        if (trimmed.length < 2) {
            _ui.value = _ui.value.copy(seriesSearchQuery = query, seriesSuggestions = emptyList(), seriesSearching = false)
            if (trimmed.isEmpty()) loadSeries(_ui.value.seriesCategoryId, "")
            return
        }
        val srvId = resolveConnectedServerId() ?: run {
            _ui.value = _ui.value.copy(seriesSearchQuery = query)
            return
        }
        val prov = providers[srvId] ?: return
        val instantLocal = localSeriesMatches(srvId, trimmed)
        _ui.value = _ui.value.copy(
            seriesSearchQuery = query,
            seriesSearching = true,
            seriesSuggestions = instantLocal.take(12),
            seriesItems = if (instantLocal.isNotEmpty()) instantLocal else _ui.value.seriesItems
        )
        seriesSuggestJob = viewModelScope.launch {
            delay(220)
            val remote = runCatching { prov.searchSeries(trimmed) }.getOrDefault(emptyList())
            cacheSeriesList(srvId, remote)
            val merged = (remote + localSeriesMatches(srvId, trimmed)).distinctBy { it.uniqueKey }
            if (_ui.value.seriesSearchQuery.trim() == trimmed) {
                _ui.value = _ui.value.copy(
                    seriesSearching = false,
                    seriesSuggestions = merged.take(12),
                    seriesItems = merged
                )
            }
        }
    }

    fun loadSeries(categoryId: String = "*", searchQuery: String = "") {
        val srvId = resolveConnectedServerId() ?: return
        val prov = providers[srvId] ?: return
        seriesSuggestJob?.cancel()
        val trimmed = searchQuery.trim()
        _ui.value = _ui.value.copy(
            activeServerId = srvId,
            seriesLoading = true,
            seriesSearching = false,
            seriesCategoryId = categoryId,
            seriesSearchQuery = searchQuery,
            seriesSuggestions = if (trimmed.length < 2) emptyList() else _ui.value.seriesSuggestions
        )
        viewModelScope.launch {
            val srvState = _ui.value.servers.firstOrNull { it.profile.id == srvId }
            if (srvState != null && srvState.seriesCategories.isEmpty()) {
                val fetchedCats = runCatching { prov.getCategories("series") }.getOrDefault(emptyList())
                if (fetchedCats.isNotEmpty()) {
                    updateServerState(srvId) { it.copy(seriesCategories = fetchedCats) }
                }
            }
            val items = runCatching {
                if (trimmed.length >= 2) prov.searchSeries(trimmed)
                else prov.getSeriesItems(categoryId, 1).first
            }.getOrDefault(emptyList()).distinctBy { it.uniqueKey }
            cacheSeriesList(srvId, items)
            _ui.value = _ui.value.copy(
                seriesItems = items,
                seriesSuggestions = if (trimmed.length >= 2) items.take(12) else emptyList(),
                seriesLoading = false
            )
        }
    }

    fun openSeriesDetails(item: SeriesItem) {
        val prov = providers[item.serverId] ?: return
        _ui.value = _ui.value.copy(
            selectedSeries = item,
            seriesDetailsItem = item,
            seasonsLoading = true,
            episodesLoading = false,
            seasons = emptyList(),
            selectedSeason = null,
            episodes = emptyList(),
            selectedImdb = null,
            selectedImdbForKey = item.uniqueKey,
            imdbLoading = true
        )
        imdbJob?.cancel()
        imdbJob = viewModelScope.launch {
            val meta = runCatching { imdbService.lookup(item.originalName.ifBlank { item.name }, isSeries = true) }.getOrNull()
            if (_ui.value.selectedImdbForKey == item.uniqueKey) {
                _ui.value = _ui.value.copy(selectedImdb = meta, imdbLoading = false)
            }
        }
        seriesLoadJob?.cancel()
        seriesLoadJob = viewModelScope.launch {
            try {
                val seas = runCatching { prov.getSeasons(item) }.getOrDefault(emptyList())
                val firstSeason = seas.firstOrNull()
                _ui.value = _ui.value.copy(
                    seasonsLoading = false,
                    seasons = seas,
                    selectedSeason = firstSeason,
                    episodesLoading = firstSeason != null && firstSeason.preloadedEpisodes.isEmpty(),
                    episodes = firstSeason?.preloadedEpisodes ?: emptyList()
                )
                if (firstSeason != null && firstSeason.preloadedEpisodes.isEmpty()) {
                    val eps = runCatching { prov.getEpisodes(item, firstSeason) }.getOrDefault(emptyList())
                    _ui.value = _ui.value.copy(episodesLoading = false, episodes = eps)
                }
            } catch (t: Throwable) {
                _ui.value = _ui.value.copy(
                    seasonsLoading = false,
                    episodesLoading = false,
                    statusBanner = "Series error: ${t.message}"
                )
            }
        }
    }

    fun closeSeriesDetails() {
        _ui.value = _ui.value.copy(seriesDetailsItem = null)
    }

    fun selectSeason(season: SeasonItem) {
        val series = _ui.value.selectedSeries ?: return
        val prov = providers[series.serverId] ?: return
        if (season.preloadedEpisodes.isNotEmpty()) {
            _ui.value = _ui.value.copy(
                selectedSeason = season,
                episodesLoading = false,
                episodes = season.preloadedEpisodes
            )
            return
        }
        _ui.value = _ui.value.copy(selectedSeason = season, episodesLoading = true, episodes = emptyList())
        seriesLoadJob?.cancel()
        seriesLoadJob = viewModelScope.launch {
            val eps = runCatching { prov.getEpisodes(series, season) }.getOrDefault(emptyList())
            _ui.value = _ui.value.copy(episodesLoading = false, episodes = eps)
        }
    }

    fun playEpisode(series: SeriesItem, ep: EpisodeItem) {
        val prov = providers[ep.serverId] ?: return
        val wasPlaying = player.state.value.isPlaying || _ui.value.previewingChannelKey != null
        val epTitle = "${series.name} · S%02dE%02d".format(ep.seasonNumber, ep.episodeNumber)
        playbackJob?.cancel()
        player.prepareLoading(epTitle, ep.title, isLive = false)
        _ui.value = _ui.value.copy(
            selectedSeries = series,
            seriesDetailsItem = null,
            previewingChannelKey = null,
            playingMediaKind = "series",
            playingVod = null,
            playingSeries = series,
            playingEpisode = ep,
            isFullscreen = true
        )
        playbackJob = viewModelScope.launch {
            try {
                if (wasPlaying && prov.type == SourceType.STALKER) delay(300)
                val (url, headers) = prov.resolveEpisodeUrl(ep)
                player.playStream(
                    url = url,
                    headers = headers,
                    title = epTitle,
                    subtitle = ep.title,
                    isLive = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                player.showError("Episode error: ${e.message ?: "Unable to resolve episode link"}")
                _ui.value = _ui.value.copy(statusBanner = "Episode error: ${e.message}")
            }
        }
    }

    // ==================== SUBTITLES (EXACT SEASON & EPISODE AWARE!) ====================

    fun openSubtitlesSearch(season: Int? = null, episode: Int? = null) {
        val st = _ui.value

        var targetSeason = season
        var targetEpisode = episode
        if (targetSeason == null || targetEpisode == null) {
            val ep = st.playingEpisode
            if (st.playingMediaKind == "series" && ep != null) {
                targetSeason = ep.seasonNumber
                targetEpisode = ep.episodeNumber
            } else {
                val m = Regex("(?i)S(\\d{1,2})\\s*E(\\d{1,3})").find(player.state.value.title)
                if (m != null) {
                    targetSeason = m.groupValues[1].toIntOrNull()
                    targetEpisode = m.groupValues[2].toIntOrNull()
                }
            }
        }

        val isSeriesSearch = targetSeason != null && targetEpisode != null && targetSeason > 0 && targetEpisode > 0

        val targetKey: String
        val rawTitle: String
        if (isSeriesSearch) {
            val ser = st.playingSeries ?: st.selectedSeries
            targetKey = ser?.uniqueKey ?: ""
            rawTitle = ser?.originalName?.ifBlank { ser.name }
                ?: player.state.value.title.substringBefore(" · S").trim()
        } else {
            val mov = st.playingVod ?: st.selectedVod
            targetKey = mov?.uniqueKey ?: ""
            rawTitle = mov?.originalName?.ifBlank { mov.name }
                ?: player.state.value.title
        }

        val cleanTitle = imdbService.cleanMediaTitle(rawTitle)
        val cachedImdbId = if (targetKey.isNotEmpty() && st.selectedImdbForKey == targetKey) {
            st.selectedImdb?.imdbId ?: ""
        } else ""

        val contextHeader = if (isSeriesSearch) {
            "$cleanTitle · S%02dE%02d".format(targetSeason, targetEpisode)
        } else {
            cleanTitle
        }

        _ui.value = _ui.value.copy(
            showSubtitlesDialog = true,
            subtitleHeaderContext = contextHeader,
            subtitlesLoading = true,
            subtitleResults = emptyList(),
            subtitleMessage = ""
        )
        viewModelScope.launch {
            var resolvedId = cachedImdbId
            if (resolvedId.isBlank() && cleanTitle.isNotBlank()) {
                val meta = runCatching { imdbService.lookup(cleanTitle, isSeriesSearch) }.getOrNull()
                resolvedId = meta?.imdbId ?: ""
            }
            val list = runCatching {
                subtitleService.search(resolvedId, cleanTitle, targetSeason, targetEpisode)
            }.getOrDefault(emptyList())
            _ui.value = _ui.value.copy(subtitlesLoading = false, subtitleResults = list)
        }
    }

    fun closeSubtitlesDialog() {
        _ui.value = _ui.value.copy(showSubtitlesDialog = false)
    }

    fun loadSubtitle(item: SubtitleItem) {
        _ui.value = _ui.value.copy(subtitlesLoading = true)
        viewModelScope.launch {
            try {
                val srtFile: File = subtitleService.downloadToUtf8Srt(item)
                player.attachExternalSubtitle(srtFile, item.language)
                _ui.value = _ui.value.copy(
                    subtitlesLoading = false,
                    showSubtitlesDialog = false,
                    statusBanner = "Subtitle loaded: ${item.title}"
                )
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(subtitlesLoading = false, subtitleMessage = "Error: ${e.message}")
            }
        }
    }

    // ==================== EPG & APK UPDATES ====================

    fun syncEpg(force: Boolean) {
        viewModelScope.launch {
            epgEngine.syncEnabledSources(force) { status ->
                _ui.value = _ui.value.copy(epgStatus = status, epgRevision = _ui.value.epgRevision + 1)
                retriggerLiveEpgSearchIfActive()
            }
        }
    }

    fun checkForUpdates(silent: Boolean = false) {
        _ui.value = _ui.value.copy(updateChecking = !silent, updateMessage = if (silent) "" else "Checking...")
        viewModelScope.launch {
            try {
                val info = ApkUpdateService.checkLatestApkRelease()
                _ui.value = _ui.value.copy(
                    updateInfo = info,
                    updateChecking = false,
                    updateMessage = if (info.hasUpdate) "v${info.version}" else if (silent) "" else "Up to date (v${ApkUpdateService.CURRENT_VERSION})"
                )
            } catch (e: Throwable) {
                if (!silent) {
                    _ui.value = _ui.value.copy(updateChecking = false, updateMessage = "Check failed: ${e.message}")
                }
            }
        }
    }

    fun downloadAndInstallApkUpdate() {
        val info = _ui.value.updateInfo ?: return
        if (info.apkDownloadUrl.isBlank()) return
        _ui.value = _ui.value.copy(updateDownloadPct = 0, updateMessage = "Downloading...")
        viewModelScope.launch {
            try {
                val apkFile = ApkUpdateService.downloadApk(getApplication(), info) { pct ->
                    _ui.value = _ui.value.copy(updateDownloadPct = pct)
                }
                _ui.value = _ui.value.copy(updateDownloadPct = null, updateMessage = "Installing...")
                ApkUpdateService.launchApkInstall(getApplication(), apkFile)
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(updateDownloadPct = null, updateMessage = "Update failed: ${e.message}")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        recorder.stopRecording()
        player.release()
    }
}
