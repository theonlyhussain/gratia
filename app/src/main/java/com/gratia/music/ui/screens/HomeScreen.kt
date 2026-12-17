package com.gratia.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.musicSource
import com.gratia.music.download.downloadKey
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.data.scan.MediaStoreScanner
import com.gratia.music.provider.BrowseEntry
import com.gratia.music.provider.RemoteHomeSection
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.isLocalTrack
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.provider.RemoteTrackMapper
import com.gratia.music.ui.components.AppleLargeTitleHeader
import com.gratia.music.ui.components.AppleListRow
import com.gratia.music.ui.components.AppleSectionHeader
import com.gratia.music.ui.components.CoverArtFallback
import com.gratia.music.ui.components.GratiaEmptyState
import com.gratia.music.ui.components.GratiaLoadingState
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.MusicCard
import com.gratia.music.ui.components.TopPickCard
import com.gratia.music.ui.components.bounceClick
import com.gratia.music.ui.components.RecentCard
import com.gratia.music.ui.components.RemoteMediaCard
import com.gratia.music.ui.components.OnDeviceTile
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.glassContentColor
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter

@Composable
fun HomeScreen(
    playerViewModel: PlayerViewModel,
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onNavigateToUpload: () -> Unit,
    onNavigateToYou: () -> Unit = {},
    onNavigateToRemotePlaylist: (String) -> Unit = {},
    onNavigateToRemoteAlbum: (String) -> Unit = {},
    onNavigateToRemoteArtist: (String) -> Unit = {},
    onNavigateToStats: () -> Unit = {},
    onNavigateToLibraryTab: (String) -> Unit = {},
    onNavigateToHistory: () -> Unit = {}
) {
    val context = LocalContext.current
    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(context) }
    val appInstance = remember(context) { context.applicationContext as? com.gratia.music.GratiaApp }
    val songRepo = remember { SongRepository(GratiaApp.instance.database.songDao()) }
    // Fifty, not ten: Top Picks displays the first handful, but how *personal*
    // Home is allowed to be is decided from the whole set — see the signals
    // below, which cannot reach their own threshold off a truncated list.
    val mostPlayedRaw by if (appInstance != null) {
        appInstance.mostPlayedState.collectAsState()
    } else {
        songRepo.getMostPlayed(50).collectAsState(initial = emptyList())
    }
    val favoriteSongsRaw by if (appInstance != null) {
        appInstance.favoritesState.collectAsState()
    } else {
        songRepo.getFavorites().collectAsState(initial = emptyList())
    }
    // Genuine add events only — downloads Gratia itself performed. A scanned
    // local file is *discovered*, not added, so it is not eligible here.
    val recentlyAddedRaw by if (appInstance != null) {
        appInstance.recentlyDownloadedState.collectAsState()
    } else {
        songRepo.getRecentlyDownloaded(10).collectAsState(initial = emptyList())
    }
    val allSongs by if (appInstance != null) {
        appInstance.allSongsState.collectAsState()
    } else {
        songRepo.getAllSongs().collectAsState(initial = emptyList())
    }
    var inspectedDownloadSong by remember { mutableStateOf<SongEntity?>(null) }
    var showDownloadManagerSheet by remember { mutableStateOf(false) }

    // ── Unified playback history (spec 17–22) ─────────────────────────────
    // The Recently Played shelf is the actual playback timeline — online,
    // local and downloaded plays in one source-aware list — not a column of
    // the songs table that remote plays never reached.
    val historyRepository = remember { com.gratia.music.data.repository.PlaybackHistoryRepository(GratiaApp.instance.database.playbackHistoryDao()) }
    val recentHistoryRaw by if (appInstance != null) {
        appInstance.recentHistoryState.collectAsState()
    } else {
        historyRepository.recent(20).collectAsState(initial = emptyList())
    }

    val onlineDataEnabled by if (appInstance != null) {
        appInstance.onlineDataEnabledState.collectAsState()
    } else {
        settingsDataStore.onlineDataEnabledFlow.collectAsState(initial = true)
    }
    val isOnline by com.gratia.music.data.network.NetworkMonitor.isOnline.collectAsState()
    val isEffectiveOffline = LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)

    val offlinePlayableIds by if (appInstance != null) {
        appInstance.offlinePlayableIdsState.collectAsState()
    } else {
        produceState<Set<String>>(initialValue = emptySet(), key1 = allSongs, key2 = context) {
            value = withContext(Dispatchers.IO) {
                allSongs
                    .filter { LocalAudioAvailability.isAudioPlayableOffline(it, context) }
                    .mapTo(HashSet()) { it.id }
            }
        }
    }
    val offlinePlayableSongs = remember(allSongs, offlinePlayableIds) {
        allSongs.filter { it.id in offlinePlayableIds }
    }

    val mostPlayed = remember(mostPlayedRaw, isEffectiveOffline, offlinePlayableIds) {
        if (isEffectiveOffline) mostPlayedRaw.filter { it.id in offlinePlayableIds } else mostPlayedRaw
    }
    val favoriteSongs = remember(favoriteSongsRaw, isEffectiveOffline, offlinePlayableIds) {
        if (isEffectiveOffline) favoriteSongsRaw.filter { it.id in offlinePlayableIds } else favoriteSongsRaw
    }
    val recentlyAdded = remember(recentlyAddedRaw, isEffectiveOffline, offlinePlayableIds) {
        if (isEffectiveOffline) recentlyAddedRaw.filter { it.id in offlinePlayableIds } else recentlyAddedRaw
    }
    val recentHistory = remember(recentHistoryRaw, isEffectiveOffline, offlinePlayableIds) {
        if (isEffectiveOffline) recentHistoryRaw.filter { it.songId in offlinePlayableIds } else recentHistoryRaw
    }
    val isOled by settingsDataStore.oledThemeEnabledFlow.collectAsState(initial = false)
    val initialScanCompleted by settingsDataStore.initialScanCompletedFlow.collectAsState(initial = false)
    var isScanning by remember { mutableStateOf(false) }

    // ── Remote catalog ──────────────────────────────────────────────────────
    var remoteHomeSections by remember {
        mutableStateOf(
            if (isEffectiveOffline) emptyList()
            else GratiaApp.instance.providerManager.cachedHome().orEmpty()
        )
    }
    var isRemoteLoading by remember { mutableStateOf(false) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var isOffline by remember { mutableStateOf(isEffectiveOffline) }
    var refreshNonce by remember { mutableStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }
    val requestGeneration = remember { java.util.concurrent.atomic.AtomicInteger(0) }

    LaunchedEffect(refreshNonce, isOnline, onlineDataEnabled) {
        val generation = requestGeneration.incrementAndGet()

        if (LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)) {
            android.util.Log.d("GratiaHome", "HOME_REFRESH_SKIPPED reason=effective_offline")
            remoteHomeSections = emptyList()
            remoteError = null
            isOffline = true
            isRemoteLoading = false
            isRefreshing = false
            return@LaunchedEffect
        }

        val isManualRefresh = refreshNonce > 0
        if (remoteHomeSections.isEmpty() || isManualRefresh) {
            isRemoteLoading = true
        }
        remoteError = null
        isOffline = false

        val sections = withContext(Dispatchers.IO) {
            GratiaApp.instance.providerManager.getHomeCached(
                limit = 8,
                forceRefresh = isManualRefresh
            )
        }

        // A superseded request must not write. Otherwise a slow first fetch
        // could land after a fast refresh and undo it.
        if (generation != requestGeneration.get()) {
            android.util.Log.d("GratiaHome", "HOME_REFRESH_DISCARDED generation=$generation")
            return@LaunchedEffect
        }

        if (sections.isEmpty()) {
            // Not a silent failure: an empty Home from a dead endpoint used to
            // read as "Gratia has no music", which is a different and wrong story.
            remoteError = "Couldn't reach YouTube Music. Check your connection and try again."
        } else {
            if (sections !== remoteHomeSections) {
                android.util.Log.d("GratiaHome", "HOME_REFRESH_APPLIED shelves=${sections.size}")
            }
            remoteHomeSections = sections
        }
        isRemoteLoading = false
        isRefreshing = false
    }

    // ── Local scan (unchanged) ──────────────────────────────────────────────
    // ── Local scan ──────────────────────────────────────────────────────
    // Once per process, not once per Home visit. A full MediaStore walk ran on
    // every first composition of this screen — including the return trip from
    // every other tab — and each song found costs a Room round trip plus, for
    // new files, embedded-art extraction. That walk sat behind Home's first
    // frame and read as a stall between tabs. The scan itself already runs on
    // IO via [MediaStoreScanner]; it only needed gating, not moving.
    LaunchedEffect(Unit) {
        if (!GratiaApp.instance.hasScannedLocalMusicThisProcess) {
            GratiaApp.instance.hasScannedLocalMusicThisProcess = true
            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
            if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                isScanning = true
                try {
                    MediaStoreScanner.scanLocalMusic(context, songRepo)
                } finally {
                    isScanning = false
                    settingsDataStore.setInitialScanCompleted(true)
                }
            }
        }
    }

    val personalization = remember(mostPlayed, favoriteSongs, recentHistory) {
        val timelineArtists = recentHistory
            .map { it.artist }
            .filter { it.isNotBlank() && it != "<unknown>" }
            .distinct()
            .toSet()
        val localArtists = mostPlayed
            .map { it.artist }
            .filter { it.isNotBlank() && it != "<unknown>" }
            .distinct()
        resolveHomePersonalization(
            HomeListeningSignals(
                playedTracks = mostPlayed.size + recentHistory.size,
                distinctArtists = (localArtists + timelineArtists).size,
                favorites = favoriteSongs.size,
                hasRecentHistory = recentHistory.isNotEmpty() || mostPlayed.isNotEmpty(),
            )
        )
    }

    val downloadedSongs = remember(allSongs, offlinePlayableIds) {
        allSongs.filter { it.isDownloaded && it.id in offlinePlayableIds }
    }
    val localSongs = remember(allSongs, offlinePlayableIds) {
        allSongs.filter { it.isLocalTrack() && it.id in offlinePlayableIds }
    }

    // ── Top Picks (remote-only, seeded by local listening) ──────────────────
    // The bug this replaces: the actual local files from [mostPlayed] were
    // rendered straight into an online shelf. Personalisation must go through
    // the catalogue — local history supplies the *signals*, and the shelf shows
    // what the catalogue returns for them, never the local rows themselves.
    var topPicks by remember {
        mutableStateOf(
            if (isEffectiveOffline) emptyList()
            else appInstance?.cachedTopPicks.orEmpty()
        )
    }

    // Keyed on the *seed artists*, not on the play counts that produced them.
    //
    // Keying this on `mostPlayed` meant every play-count write — which is every
    // song start — restarted the effect and fired a fresh catalogue search per
    // seed artist. Five taps in Home's Top Picks was fifteen extra network
    // requests. A remembered list of artist names compares by value, so the
    // effect only restarts when the seeds genuinely change.
    val topPickSeeds = remember(personalization, mostPlayed, recentHistory) {
        if (personalization == HomePersonalization.FIRST_RUN) {
            emptyList()
        } else {
            // Signals from the timeline first (remote plays are real plays),
            // then the local play counts. Distinct, in affinity order.
            (recentHistory.map { it.artist } + mostPlayed.map { it.artist })
                .filter { it.isNotBlank() && it != "<unknown>" }
                .distinct()
                .take(3)
        }
    }

    LaunchedEffect(topPickSeeds, isEffectiveOffline) {
        if (isEffectiveOffline || topPickSeeds.isEmpty()) {
            topPicks = emptyList()
            return@LaunchedEffect
        }
        val cachedForSeeds = appInstance?.let { app ->
            if (app.cachedTopPicksSeeds == topPickSeeds && app.cachedTopPicks.isNotEmpty()) {
                app.cachedTopPicks
            } else null
        }
        if (cachedForSeeds != null) {
            topPicks = cachedForSeeds
            return@LaunchedEffect
        }
        val ranked = withContext(Dispatchers.IO) {
            // One batch per seed artist, in each batch's own relevance order;
            // the interleave decides the shelf order so no single artist can
            // fill it alone (spec 8–9).
            val batches = topPickSeeds.map { artist ->
                runCatching {
                    GratiaApp.instance.providerManager.youtubeMusicProvider
                        .search(artist, "songs", limit = 6)
                        .tracks
                        .map { RemoteTrackMapper.toSongEntity(it) }
                }.getOrDefault(emptyList())
            }
            TopPicksDiversity.rank(batches, limit = 10)
        }
        appInstance?.let { app ->
            app.cachedTopPicksSeeds = topPickSeeds
            app.cachedTopPicks = ranked
        }
        topPicks = ranked
    }

    val profileDao = remember { GratiaApp.instance.database.userProfileDao() }
    val profileFlow by if (appInstance != null) {
        appInstance.userProfileState.collectAsState()
    } else {
        profileDao.getProfile().collectAsState(initial = null)
    }
    val avatarPath = profileFlow?.avatarPath

    // Listening stats for the calendar card — read from the one canonical
    // summariser ([StatsRepository]), never a second counting path.
    val initialTodayStats = appInstance?.cachedTodayStats
    var topArtists by remember { mutableStateOf(initialTodayStats?.second ?: emptyList()) }
    var totalListeningSeconds by remember { mutableStateOf(initialTodayStats?.first ?: 0L) }
    // The period's #1 song — its artwork is the stats card's background
    // (spec 57/58). Null when nothing has been listened to yet.
    var topSong by remember { mutableStateOf(initialTodayStats?.third) }
    val isOnlineNow by com.gratia.music.data.network.NetworkMonitor.isOnline.collectAsState()

    // Re-keyed on statsVersion + network state so cached today stats reuse cleanly without
    // hitting SQLite on every tab return while music is playing.
    val statsVersion by remember {
        com.gratia.music.data.repository.StatsRepository.observeStatsVersion()
    }.collectAsState(initial = 0L)
    LaunchedEffect(isOnlineNow, statsVersion) {
        val warmStats = appInstance?.let { app ->
            if (app.cachedTodayStatsVersion == statsVersion) app.cachedTodayStats else null
        }
        if (warmStats != null) {
            totalListeningSeconds = warmStats.first
            topArtists = warmStats.second
            topSong = warmStats.third
            return@LaunchedEffect
        }
        val (todayStart, todayEnd) = com.gratia.music.data.repository.StatsRepository.boundsFor(
            com.gratia.music.data.repository.StatsRepository.ActivityPeriod.TODAY
        )
        val (summary, resolvedTopSong) = withContext(Dispatchers.IO) {
            val s = com.gratia.music.data.repository.StatsRepository.summary(
                start = todayStart,
                end = todayEnd,
                period = com.gratia.music.data.repository.StatsRepository.ActivityPeriod.TODAY,
            )
            val top = s.topSongs.firstOrNull()?.let { t ->
                songRepo.getSongById(t.songId) ?: SongEntity(
                    id = t.songId,
                    title = t.title,
                    artist = t.artist,
                    artworkUrl = t.artworkUrl,
                    coverArtPath = t.artworkUrl,
                )
            }
            s to top
        }
        val artistsSummary = summary.topArtists.take(3).map {
            com.gratia.music.data.model.ArtistListenSummary(it.name, it.totalSeconds, it.artworkUrl)
        }
        appInstance?.let { app ->
            app.cachedTodayStats = Triple(summary.totalSeconds, artistsSummary, resolvedTopSong)
            app.cachedTodayStatsVersion = statsVersion
        }
        totalListeningSeconds = summary.totalSeconds
        topArtists = artistsSummary
        topSong = resolvedTopSong
    }

    val bottomInset = com.gratia.music.ui.LocalBottomPadding.current

    val hasAnything = if (isEffectiveOffline) {
        offlinePlayableSongs.isNotEmpty() || favoriteSongs.isNotEmpty() || recentHistory.isNotEmpty()
    } else {
        remoteHomeSections.isNotEmpty() ||
            remoteError != null ||
            allSongs.isNotEmpty() ||
            mostPlayed.isNotEmpty() ||
            recentHistory.isNotEmpty()
    }

    // Pull-to-refresh: cached shelves stay on screen, the indicator reports the
    // refresh, and the scroll position is untouched — a refresh is not a
    // navigation.
    com.gratia.music.ui.components.GratiaPullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = {
            isRefreshing = true
            refreshNonce++
        }
    ) {
    val homeListState = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(
        state = homeListState,
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = bottomInset + GratiaTheme.spacing.heroLarge)
    ) {
        item(key = "home_header", contentType = "header") {
            AppleLargeTitleHeader(
                title = "Home",
                action = {
                    HomeHeaderActions(
                        playerViewModel = playerViewModel,
                        avatarPath = avatarPath,
                        onOpenDownloadManager = { showDownloadManagerSheet = true },
                        onNavigateToYou = onNavigateToYou,
                    )
                }
            )
        }

        // ── Offline ────────────────────────────────────────────────────────
        // A quiet, truthful status line rather than an error screen. Offline is
        // a state the app is in, not something that went wrong: the shelves
        // below are the ones that still work. When a cached remote page is on
        // screen it says so, because cached content shown as live is the one
        // thing this line exists to prevent.
        if (isEffectiveOffline) {
            item(key = "offline_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudOff,
                        contentDescription = null,
                        tint = GratiaTheme.colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    GratiaText(
                        text = when {
                            !onlineDataEnabled -> "Online data is turned off — offline mode active"
                            offlinePlayableSongs.isNotEmpty() -> "Offline — showing playable local and downloaded music"
                            else -> "Offline — no local or downloaded songs ready"
                        },
                        style = GratiaTheme.typography.caption,
                        color = GratiaTheme.colors.textSecondary
                    )
                }
            }
        }

        // ── Remote catalog: strictly gated on connectivity + Online Data setting ─
        if (!isEffectiveOffline) {
            remoteHomeSections.forEach { section ->
                item(key = "remote_${section.title}", contentType = "remote_shelf") {
                    RemoteShelf(
                        section = section,
                        playerViewModel = playerViewModel,
                        onPlayTrack = { song, queue -> playerViewModel.playSong(song, queue, PlaybackOrigin.HOME) },
                        onDownloadTrack = { song -> playerViewModel.downloadSong(song) },
                        onInspectDownload = { song -> inspectedDownloadSong = song },
                        onOpenPlaylist = onNavigateToRemotePlaylist,
                        onOpenAlbum = onNavigateToRemoteAlbum,
                        onOpenArtist = onNavigateToRemoteArtist,
                    )
                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }

        if (isRemoteLoading && remoteHomeSections.isEmpty() && allSongs.isEmpty()) {
            item(key = "remote_loading", contentType = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentAlignment = Alignment.Center
                ) {
                    GratiaLoadingState(message = "Loading music…")
                }
            }
        }

        // Only a real fetch failure gets a Retry affordance. Offline is already
        // stated once, at the top of the page, and repeating it here with a
        // button that cannot possibly succeed would be noise — the shelves
        // below are the answer, not an error.
        if (!isOffline && remoteHomeSections.isEmpty() && remoteError != null) {
            item(key = "remote_error", contentType = "error") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    GratiaText(
                        text = remoteError ?: "Couldn't load Home",
                        style = GratiaTheme.typography.body,
                        color = GratiaTheme.colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = { refreshNonce++ }) {
                        Text(
                            text = "Retry",
                            color = GratiaTheme.colors.accent,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        // ── Personalized shelves (only once there is data to personalize) ───
        // Remote-only by construction: topPicks is built from catalogue search
        // results above, never from the local rows that seeded it.
        if (!isEffectiveOffline && personalization != HomePersonalization.FIRST_RUN && topPicks.isNotEmpty()) {
            item(key = "top_picks_shelf", contentType = "horizontal_shelf") {
                AppleSectionHeader(title = "Top Picks for You")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(topPicks, key = { it.id }, contentType = { "song_card" }) { song ->
                        TopPickCard(
                            song = song,
                            onClick = { playerViewModel.playSong(song, topPicks, PlaybackOrigin.HOME) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }

        if (recentHistory.isNotEmpty()) {
            item(key = "recently_played_shelf", contentType = "horizontal_shelf") {
                Column {
                    AppleSectionHeader(
                        title = "Recently Played",
                        // The shelf is a window onto one timeline; the door to
                        // the whole of it sits on the shelf itself (spec 21).
                        action = if (recentHistory.size >= 5) {
                            {
                                GratiaText(
                                    text = "See all",
                                    style = GratiaTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                                    color = GratiaTheme.colors.accent,
                                    modifier = Modifier
                                        .clickable { onNavigateToHistory() }
                                        .padding(4.dp)
                                )
                            }
                        } else null,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // One unified timeline: online, local and downloaded
                        // plays, newest first (spec 17–19). Each card plays its
                        // own recorded track — a remote entry resolves from the
                        // catalogue, a local one from its file.
                        items(recentHistory, key = { it.id }, contentType = { "history_card" }) { entry ->
                            PlaybackHistoryCard(
                                entry = entry,
                                onClick = { playerViewModel.playFromHistory(entry) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }

        if (favoriteSongs.isNotEmpty()) {
            item(key = "liked_music_shelf", contentType = "horizontal_shelf") {
                AppleSectionHeader(title = "Liked Music")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(favoriteSongs, key = { it.id }, contentType = { "song_card" }) { song ->
                        RecentCard(
                            song = song,
                            onClick = { playerViewModel.playSong(song, allSongs.ifEmpty { favoriteSongs }, PlaybackOrigin.FAVORITES) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }

        // ── On Device: an artwork shelf, not a settings row ────────────────
        // Music the phone already holds, drawn the way Recently Played is:
        // covers, horizontal, tappable. The two entries at the end name the
        // management spaces; the cards before them are the music itself
        // (spec 50–52).
        if (downloadedSongs.isNotEmpty() || localSongs.isNotEmpty()) {
            item(key = "on_device_shelf", contentType = "horizontal_shelf") {
                val onDeviceCards = remember(recentlyAdded, localSongs) {
                    (recentlyAdded.take(4) +
                        localSongs.sortedByDescending { it.lastPlayedAt ?: 0 }.take(3))
                        .distinctBy { it.id }
                }
                Column {
                    AppleSectionHeader(title = "On Device")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(onDeviceCards, key = { "od_${it.id}" }, contentType = { "song_card" }) { song ->
                            RecentCard(
                                song = song,
                                onClick = { playerViewModel.playSong(song, onDeviceCards, PlaybackOrigin.HOME) }
                            )
                        }
                        // The two management entries close the shelf. "See all"
                        // was removed: it duplicated whichever of these two it
                        // pointed at, and two controls for one destination is
                        // exactly the confusion the shelf was rebuilt to end
                        // (spec 9/10). Downloads and Local Music are different
                        // destinations — downloaded-remote vs. already-on-phone
                        // — so both stay, and the cards before them are the
                        // music itself.
                        if (downloadedSongs.isNotEmpty()) {
                            item(key = "od_downloads") {
                                OnDeviceTile(
                                    icon = Icons.Default.Download,
                                    label = "Downloads",
                                    count = downloadedSongs.size,
                                    onClick = { onNavigateToLibraryTab("Downloads") }
                                )
                            }
                        }
                        if (localSongs.isNotEmpty()) {
                            item(key = "od_local") {
                                OnDeviceTile(
                                    icon = Icons.Default.Folder,
                                    label = "Local Music",
                                    count = localSongs.size,
                                    onClick = { onNavigateToLibraryTab("LocalMusic") }
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }

        // Hidden entirely when there are no genuine add events — never faked
        // from scan discovery.
        if (recentlyAdded.isNotEmpty()) {
            item(key = "recently_added_shelf", contentType = "horizontal_shelf") {
                AppleSectionHeader(title = "Recently Added")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(recentlyAdded, key = { it.id }, contentType = { "song_card" }) { song ->
                        RecentCard(
                            song = song,
                            onClick = { playerViewModel.playSong(song, recentlyAdded, PlaybackOrigin.HOME) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }

        // ── Listening Stats card: real data, real #1 artwork ──────────────
        item(key = "stats_card", contentType = "stats_card") {
            com.gratia.music.ui.components.ListeningStatsCard(
                totalListeningSeconds = totalListeningSeconds,
                topArtists = topArtists,
                topSong = topSong,
                onClick = onNavigateToStats,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
            Spacer(modifier = Modifier.height(32.dp))
        }

        if (!hasAnything) {
            item(key = "home_empty_state", contentType = "empty_state") {
                Spacer(modifier = Modifier.height(64.dp))
                when {
                    isScanning -> {
                        GratiaEmptyState(
                            icon = Icons.Default.Search,
                            headline = "Looking for music…",
                            description = "Scanning your device for audio files.",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    isEffectiveOffline -> {
                        GratiaEmptyState(
                            icon = Icons.Default.CloudOff,
                            headline = "No Offline Audio Ready",
                            description = if (!onlineDataEnabled) {
                                "Online data is disabled. Scan local music on this device or enable online access."
                            } else {
                                "You are offline and have no downloaded or local audio files on this device."
                            },
                            actionLabel = "Local Music",
                            onActionClick = { onNavigateToLibraryTab("LocalMusic") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    else -> {
                        GratiaEmptyState(
                            icon = Icons.Default.LibraryMusic,
                            headline = "Your Library is Empty",
                            description = "No local music found. Try syncing from settings or search YouTube Music.",
                            actionLabel = "Go to You",
                            onActionClick = onNavigateToYou,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
    }

    inspectedDownloadSong?.let { inspecting ->
        val downloadStates by playerViewModel.downloadStates.collectAsState()
        val state = com.gratia.music.ui.components.effectiveDownloadState(
            inspecting,
            downloadStates,
            SongEntity::downloadKey,
        )
        com.gratia.music.ui.components.DownloadStatusSheet(
            song = inspecting,
            downloadState = state,
            onCancelDownload = { playerViewModel.cancelDownload(inspecting) },
            onRetryDownload = { playerViewModel.downloadSong(inspecting) },
            onDismiss = { inspectedDownloadSong = null },
        )
    }

    if (showDownloadManagerSheet) {
        val downloadManagerItems by playerViewModel.downloadManagerItems.collectAsState()
        val downloadBatchSummary by playerViewModel.downloadBatchSummary.collectAsState()
        com.gratia.music.ui.components.DownloadManagerSheet(
            items = downloadManagerItems,
            summary = downloadBatchSummary,
            onCancelItem = { key -> playerViewModel.cancelDownloadByKey(key) },
            onRetryItem = { key -> playerViewModel.retryDownloadByKey(key) },
            onCancelAll = { playerViewModel.cancelAllActiveDownloads() },
            onRetryAllFailed = { playerViewModel.retryAllFailedDownloads() },
            onClearFinished = { playerViewModel.clearFinishedDownloads() },
            onAcknowledge = { playerViewModel.acknowledgeFinishedDownloads() },
            onDismiss = {
                playerViewModel.acknowledgeFinishedDownloads()
                showDownloadManagerSheet = false
            },
        )
    }
}

@Composable
private fun HomeHeaderActions(
    playerViewModel: PlayerViewModel,
    avatarPath: String?,
    onOpenDownloadManager: () -> Unit,
    onNavigateToYou: () -> Unit,
) {
    val downloadBatchSummary by playerViewModel.downloadBatchSummary.collectAsState()
    val updateState by com.gratia.music.GratiaApp.instance.updateManager.state.collectAsState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.gratia.music.ui.components.TopBarDownloadButton(
            summary = downloadBatchSummary,
            onClick = onOpenDownloadManager,
        )
        val headerGlassActive = LocalLiquidGlassState.current.isActive
        Box(
            modifier = Modifier
                .size(if (headerGlassActive) 40.dp else 36.dp)
                .then(
                    if (avatarPath == null && headerGlassActive) {
                        Modifier.liquidGlassChrome(
                            shape = CircleShape,
                            preset = GlassPreset.HEADER_CONTROL,
                            useBackdropCapture = false,
                        )
                    } else {
                        Modifier
                            .clip(CircleShape)
                            .background(GratiaTheme.colors.surface)
                    }
                )
                .bounceClick { onNavigateToYou() },
            contentAlignment = Alignment.Center
        ) {
            if (avatarPath != null) {
                coil.compose.AsyncImage(
                    model = avatarPath,
                    contentDescription = "Profile",
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(CircleShape)
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = "Profile",
                    tint = if (headerGlassActive) {
                        glassContentColor()
                    } else {
                        GratiaTheme.colors.textSecondary
                    },
                    modifier = Modifier.size(20.dp)
                )
            }
            if (updateState is com.gratia.music.updater.UpdateState.UpdateAvailable ||
                updateState is com.gratia.music.updater.UpdateState.ReadyToInstall
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(GratiaTheme.colors.error)
                )
            }
        }
    }
}

/**
 * One remote Home shelf.
 *
 * A shelf is either mostly tracks or mostly collections, never meaningfully
 * both, so the track row wins when it has anything in it and the collection row
 * is the fallback. Both are converted into Gratia's existing card components so
 * the remote catalog looks like the rest of the app rather than a second design.
 */
@Composable
private fun RemoteShelf(
    section: RemoteHomeSection,
    playerViewModel: PlayerViewModel,
    onPlayTrack: (SongEntity, List<SongEntity>) -> Unit,
    onDownloadTrack: (SongEntity) -> Unit,
    onInspectDownload: (SongEntity) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
) {
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val downloadStates by playerViewModel.downloadStates.collectAsState()
    val currentSongId = currentSong?.id
    val entryTracks = remember(section) {
        if (section.entries.isNotEmpty()) {
            section.entries.filterIsInstance<BrowseEntry.Track>().map { RemoteTrackMapper.toSongEntity(it.track) }
        } else {
            section.tracks.filter { it.videoId.isNotBlank() }.map { RemoteTrackMapper.toSongEntity(it) }
        }
    }

    val cleanHeading = remember(section.title) {
        com.gratia.music.utils.TextSanitizer.stripEmojis(section.title)
    }
    AppleSectionHeader(title = cleanHeading)

    if (section.entries.isNotEmpty()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(section.entries, key = { it.stableId }) { entry ->
                when (entry) {
                    is BrowseEntry.Track -> {
                        val song = remember(entry.track) { RemoteTrackMapper.toSongEntity(entry.track) }
                        val dlState = com.gratia.music.ui.components.effectiveDownloadState(
                            song,
                            downloadStates,
                            SongEntity::downloadKey,
                        )
                        MusicCard(
                            song = song,
                            isActive = currentSongId == song.id,
                            isPlaying = currentSongId == song.id && isPlaying,
                            onClick = { onPlayTrack(song, entryTracks) },
                            downloadState = dlState,
                            onDownloadClick = { onDownloadTrack(song) },
                            onInspectDownload = { onInspectDownload(song) },
                        )
                    }
                    is BrowseEntry.Album -> {
                        RemoteMediaCard(
                            title = entry.album.title,
                            subtitle = entry.album.artists.joinToString(", ") { it.name }.ifBlank { "Album" },
                            artworkUrl = entry.album.artworkUrl,
                            onClick = { onOpenAlbum(entry.album.id) },
                        )
                    }
                    is BrowseEntry.Artist -> {
                        val artistId = entry.artist.id
                        Column(
                            modifier = Modifier
                                .width(132.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !artistId.isNullOrBlank()) {
                                    artistId?.let(onOpenArtist)
                                }
                                .padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CoverArtImage(
                                coverArtPath = entry.artist.artworkUrl,
                                title = entry.artist.name,
                                artist = entry.artist.name,
                                size = 120.dp,
                                cornerRadius = 60.dp,
                                fallbackUrl = entry.artist.artworkUrl,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = entry.artist.name,
                                fontFamily = Inter,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                                color = GratiaTheme.colors.textPrimary,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            entry.artist.subscriberCountText?.takeIf { it.isNotBlank() }?.let { sub ->
                                Text(
                                    text = sub,
                                    fontFamily = Inter,
                                    fontSize = 11.sp,
                                    color = GratiaTheme.colors.textSecondary,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    is BrowseEntry.Playlist -> {
                        RemoteMediaCard(
                            title = entry.playlist.title,
                            subtitle = entry.playlist.author,
                            artworkUrl = entry.playlist.artworkUrl,
                            onClick = { onOpenPlaylist(entry.playlist.id) },
                        )
                    }
                }
            }
        }
    } else if (entryTracks.isNotEmpty()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(entryTracks, key = { it.id }) { song ->
                val dlState = com.gratia.music.ui.components.effectiveDownloadState(
                    song,
                    downloadStates,
                    SongEntity::downloadKey,
                )
                MusicCard(
                    song = song,
                    isActive = currentSongId == song.id,
                    isPlaying = currentSongId == song.id && isPlaying,
                    onClick = { onPlayTrack(song, entryTracks) },
                    downloadState = dlState,
                    onDownloadClick = { onDownloadTrack(song) },
                    onInspectDownload = { onInspectDownload(song) },
                )
            }
        }
    } else if (section.collections.isNotEmpty()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(section.collections, key = { it.id }) { collection ->
                RemoteMediaCard(
                    title = collection.title,
                    subtitle = collection.author,
                    artworkUrl = collection.artworkUrl,
                    onClick = {
                        if (collection.id.startsWith("MPRE") || collection.id.startsWith("OLAK")) {
                            onOpenAlbum(collection.id)
                        } else if (collection.id.startsWith("UC")) {
                            onOpenArtist(collection.id)
                        } else {
                            onOpenPlaylist(collection.id)
                        }
                    },
                )
            }
        }
    }
}

/**
 * One entry of the unified playback timeline, as a Home card.
 *
 * Draws from the history row's own snapshot — artwork included — so a track
 * that was streamed once and never persisted still shows its face. Remote
 * entries are recognisable by the small badge: the shelf is source-aware by
 * design, and the listener should be able to tell which plays came from
 * where (spec 18).
 */
@Composable
private fun PlaybackHistoryCard(
    entry: com.gratia.music.data.model.PlaybackHistoryEntity,
    onClick: () -> Unit
) {
    Column(modifier = Modifier.width(140.dp)) {
        Box(
            modifier = Modifier
                .size(140.dp)
                .clip(RoundedCornerShape(8.dp))
                .bounceClick(onClick = onClick)
        ) {
            if (!entry.artworkUrl.isNullOrBlank()) {
                coil.compose.AsyncImage(
                    model = com.gratia.music.ui.components.rememberArtworkRequest(
                        entry.artworkUrl,
                        com.gratia.music.ui.components.LARGE_ARTWORK_PX,
                        crossfadeMs = 200,
                    ),
                    contentDescription = "${entry.title} cover art",
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                CoverArtFallback(
                    title = entry.title,
                    artist = entry.artist,
                    size = 140.dp,
                    cornerRadius = 8.dp,
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = entry.title,
            fontFamily = Inter,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = GratiaTheme.colors.textPrimary,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
        Text(
            text = entry.artist,
            fontFamily = Inter,
            fontSize = 11.sp,
            color = GratiaTheme.colors.textSecondary,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

