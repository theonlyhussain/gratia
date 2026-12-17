/*
 * Adapted from SimpMusic (https://github.com/maxrave-dev/SimpMusic)
 * Copyright (C) Nguyen Duc Tuan
 * Licensed under GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.GratiaApp
import com.gratia.music.data.CacheManager
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.PlaylistEntity
import com.gratia.music.data.model.PlaylistSongCrossRef
import com.gratia.music.data.model.SavedAlbumEntity
import com.gratia.music.data.model.SavedArtistEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.isLocalTrack
import com.gratia.music.data.network.NetworkMonitor
import com.gratia.music.data.repository.SavedAlbumRepository
import com.gratia.music.data.repository.SavedArtistRepository
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.LocalNavController
import com.gratia.music.ui.LocalSnackbarHostState
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.ui.components.EmptyStateView
import com.gratia.music.ui.components.PlayingIndicator
import com.gratia.music.ui.components.SimpChip
import com.gratia.music.ui.components.SimpCollectionPreview
import com.gratia.music.ui.components.SimpCreatePlaylistGridTile
import com.gratia.music.ui.components.SimpGridTile
import com.gratia.music.ui.components.SimpLibraryGridCells
import com.gratia.music.ui.components.SimpLibraryOverview
import com.gratia.music.ui.components.SimpLibraryTilingBox
import com.gratia.music.ui.components.SimpOfflineCachePreview
import com.gratia.music.ui.components.SimpSelectedSongsBottomSheet
import com.gratia.music.ui.components.SimpSongSelectionTopAppBar
import com.gratia.music.ui.components.SongRow
import com.gratia.music.ui.components.pluralLabel
import com.gratia.music.ui.components.rememberSimpSongSelectionState
import com.gratia.music.ui.components.toArtworkPreview
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import com.gratia.music.utils.ArtistParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal enum class LibraryChip(val label: String) {
    YOUR_LIBRARY("Your Library"),
    PLAYLISTS("Playlists"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    SONGS("Songs"),
    SAVED("Saved"),
    FOLDERS("Folders"),
    GENRES("Genres"),
}

private data class LibraryOfflineSnapshot(
    val downloadedSongs: List<SongEntity> = emptyList(),
    val localSongs: List<SongEntity> = emptyList(),
    val offlinePlayableSongs: List<SongEntity> = emptyList(),
)

internal enum class LibraryDetailView {
    NONE,
    FAVORITES,
    DOWNLOADS,
    MOST_PLAYED,
    OFFLINE_CACHE,
    LOCAL_MUSIC,
}

private enum class LibrarySortMode(val label: String) {
    RECENT("Recent"),
    TITLE("Title A–Z"),
    ARTIST("Artist"),
    MOST_PLAYED("Most Played"),
}

@Composable
fun LibraryScreen(
    playerViewModel: PlayerViewModel,
    onNavigateToAlbum: (String) -> Unit,
    onNavigateToArtist: (String) -> Unit,
    onNavigateToRemoteArtist: (String) -> Unit = {},
    onNavigateToRemoteAlbum: (String) -> Unit = {},
    onNavigateToFolder: (String) -> Unit = {},
    onNavigateToGenre: (String) -> Unit = {},
    onNavigateToStats: () -> Unit = {},
    initialTab: String? = null,
) {
    val navController = LocalNavController.current
    val launchedDirectlyToDetail = remember(initialTab) {
        initialTab in setOf("Downloads", "LocalMusic", "Favorites", "MostPlayed", "OfflineCache")
    }
    var lastAppliedTab by rememberSaveable { mutableStateOf(initialTab) }
    var activeDetail by rememberSaveable {
        mutableStateOf(
            when (initialTab) {
                "Downloads" -> LibraryDetailView.DOWNLOADS
                "LocalMusic" -> LibraryDetailView.LOCAL_MUSIC
                "Favorites" -> LibraryDetailView.FAVORITES
                "MostPlayed" -> LibraryDetailView.MOST_PLAYED
                "OfflineCache" -> LibraryDetailView.OFFLINE_CACHE
                else -> LibraryDetailView.NONE
            },
        )
    }

    val initialChip = remember(initialTab) {
        when (initialTab) {
            "Playlists" -> LibraryChip.PLAYLISTS
            "Albums" -> LibraryChip.ALBUMS
            "Artists" -> LibraryChip.ARTISTS
            "Songs" -> LibraryChip.SONGS
            "SavedArtists", "Saved" -> LibraryChip.SAVED
            "Folders" -> LibraryChip.FOLDERS
            "Genres" -> LibraryChip.GENRES
            else -> LibraryChip.YOUR_LIBRARY
        }
    }

    var currentChip by rememberSaveable { mutableStateOf(initialChip) }

    // Only synchronize external initialTab when the argument itself changes
    // (never overwrite currentChip/activeDetail when popping back from a child destination).
    LaunchedEffect(initialTab) {
        if (initialTab != lastAppliedTab) {
            lastAppliedTab = initialTab
            activeDetail = when (initialTab) {
                "Downloads" -> LibraryDetailView.DOWNLOADS
                "LocalMusic" -> LibraryDetailView.LOCAL_MUSIC
                "Favorites" -> LibraryDetailView.FAVORITES
                "MostPlayed" -> LibraryDetailView.MOST_PLAYED
                "OfflineCache" -> LibraryDetailView.OFFLINE_CACHE
                else -> LibraryDetailView.NONE
            }
            if (initialTab != null) {
                currentChip = initialChip
            }
        }
    }

    val closeDetail: () -> Unit = {
        if (launchedDirectlyToDetail) {
            navController.popBackStack()
        } else {
            activeDetail = LibraryDetailView.NONE
        }
    }

    val isTabActive = com.gratia.music.ui.LocalIsTabActive.current
    androidx.activity.compose.BackHandler(enabled = isTabActive && activeDetail != LibraryDetailView.NONE) {
        closeDetail()
    }

    androidx.activity.compose.BackHandler(
        enabled = isTabActive &&
            activeDetail == LibraryDetailView.NONE &&
            currentChip != LibraryChip.YOUR_LIBRARY &&
            initialTab == null,
    ) {
        currentChip = LibraryChip.YOUR_LIBRARY
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Keep LibraryRootView mounted behind activeDetail so scroll offsets & selected
        // sub-tab are preserved cleanly on Back.
        LibraryRootView(
            playerViewModel = playerViewModel,
            currentChip = currentChip,
            onSelectChip = { currentChip = it },
            onOpenDetail = { activeDetail = it },
            onNavigateToAlbum = onNavigateToAlbum,
            onNavigateToArtist = onNavigateToArtist,
            onNavigateToRemoteArtist = onNavigateToRemoteArtist,
            onNavigateToRemoteAlbum = onNavigateToRemoteAlbum,
            onNavigateToFolder = onNavigateToFolder,
            onNavigateToGenre = onNavigateToGenre,
            onNavigateToPlaylist = { playlistId -> navController.navigate("playlist/$playlistId") },
            onNavigateToLibrarySync = { navController.navigate("settings/library") },
            onNavigateToStats = onNavigateToStats,
        )

        AnimatedVisibility(visible = activeDetail != LibraryDetailView.NONE) {
            LibraryDetailScreen(
                detail = activeDetail,
                playerViewModel = playerViewModel,
                onBack = closeDetail,
                onOpenDownloads = { activeDetail = LibraryDetailView.DOWNLOADS },
                onNavigateToAlbum = onNavigateToAlbum,
                onNavigateToArtist = onNavigateToArtist,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun LibraryRootView(
    playerViewModel: PlayerViewModel,
    currentChip: LibraryChip = LibraryChip.YOUR_LIBRARY,
    onSelectChip: (LibraryChip) -> Unit = {},
    onOpenDetail: (LibraryDetailView) -> Unit = {},
    onNavigateToAlbum: (String) -> Unit,
    onNavigateToArtist: (String) -> Unit,
    onNavigateToRemoteArtist: (String) -> Unit = {},
    onNavigateToRemoteAlbum: (String) -> Unit = {},
    onNavigateToFolder: (String) -> Unit = {},
    onNavigateToGenre: (String) -> Unit = {},
    onNavigateToPlaylist: (String) -> Unit = {},
    onNavigateToLibrarySync: () -> Unit = {},
    onNavigateToStats: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = LocalSnackbarHostState.current
    val db = remember { GratiaApp.instance.database }
    val songRepo = remember { SongRepository(db.songDao()) }
    val playlistDao = remember { db.playlistDao() }
    val savedArtistDao = remember { db.savedArtistDao() }
    val savedAlbumDao = remember { db.savedAlbumDao() }
    val lyricsDao = remember { db.lyricsDao() }
    val settingsDataStore = remember { SettingsDataStore(context) }

    val appInstance = remember(context) { context.applicationContext as? com.gratia.music.GratiaApp }
    val allSongs by if (appInstance != null) {
        appInstance.allSongsState.collectAsState()
    } else {
        songRepo.getAllSongs().collectAsState(initial = emptyList())
    }
    val playlists by if (appInstance != null) {
        appInstance.playlistsState.collectAsState()
    } else {
        playlistDao.getAllPlaylists().collectAsState(initial = emptyList())
    }
    val savedArtists by if (appInstance != null) {
        appInstance.savedArtistsState.collectAsState()
    } else {
        savedArtistDao.getAllSavedArtists().collectAsState(initial = emptyList())
    }
    val savedAlbums by if (appInstance != null) {
        appInstance.savedAlbumsState.collectAsState()
    } else {
        savedAlbumDao.getAllSavedAlbums().collectAsState(initial = emptyList())
    }
    val distinctLyricsSongCount by if (appInstance != null) {
        appInstance.cachedLyricsSongCountState.collectAsState()
    } else {
        lyricsDao.getCachedLyricsSongCount().collectAsState(initial = 0)
    }
    val lyricsVersionCount by if (appInstance != null) {
        appInstance.lyricsVersionCountState.collectAsState()
    } else {
        lyricsDao.getLyricsVersionCount().collectAsState(initial = 0)
    }
    val favoriteIds by playerViewModel.favoriteSongIds.collectAsState()
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val onlineDataEnabled by if (appInstance != null) {
        appInstance.onlineDataEnabledState.collectAsState()
    } else {
        settingsDataStore.onlineDataEnabledFlow.collectAsState(initial = true)
    }
    val isOnline by NetworkMonitor.isOnline.collectAsState()
    val isEffectiveOffline = LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)

    val playbackAudioCache = remember { com.gratia.music.player.PlaybackAudioCache.getInstance(context) }
    val cachedAudioEntries by if (appInstance != null) {
        appInstance.verifiedCachedAudioState.collectAsState()
    } else {
        playbackAudioCache.observeVerifiedCachedSongs().collectAsState(initial = emptyList())
    }
    LaunchedEffect(Unit) {
        if (appInstance == null || !appInstance.hasRunAudioCacheMaintenanceThisProcess) {
            appInstance?.hasRunAudioCacheMaintenanceThisProcess = true
            playbackAudioCache.runMaintenance()
        }
    }

    val offlineIdsFromApp = (context.applicationContext as? com.gratia.music.GratiaApp)?.offlinePlayableIdsState
    val offlinePlayableIds by if (offlineIdsFromApp != null) {
        offlineIdsFromApp.collectAsState()
    } else {
        produceState<Set<String>>(initialValue = emptySet(), key1 = allSongs, key2 = context) {
            value = withContext(Dispatchers.IO) {
                allSongs
                    .filter { LocalAudioAvailability.isAudioPlayableOffline(it, context) }
                    .mapTo(HashSet()) { it.id }
            }
        }
    }
    val offlineIndex = remember(allSongs, offlinePlayableIds) {
        val playable = allSongs.filter { it.id in offlinePlayableIds }
        LibraryOfflineSnapshot(
            downloadedSongs = playable.filter { it.isDownloaded }.sortedByDescending { it.updatedAt },
            localSongs = playable.filter { it.isLocalTrack() }.sortedByDescending { it.createdAt },
            offlinePlayableSongs = playable,
        )
    }
    val downloadedSongs = offlineIndex.downloadedSongs
    val localSongs = offlineIndex.localSongs
    val offlinePlayableSongs = offlineIndex.offlinePlayableSongs
    val visibleSongs = remember(allSongs, offlinePlayableSongs, isEffectiveOffline) {
        if (isEffectiveOffline) offlinePlayableSongs else allSongs
    }
    val favoriteSongs = remember(visibleSongs, favoriteIds) {
        visibleSongs.filter { it.isFavorite || favoriteIds.contains(it.id) }
    }
    val mostPlayedSongs = remember(visibleSongs) {
        visibleSongs.filter { it.playCount > 0 }.sortedByDescending { it.playCount }
    }
    val recentlyAddedSongs = remember(visibleSongs, localSongs, downloadedSongs, isEffectiveOffline) {
        val base = if (isEffectiveOffline) (downloadedSongs + localSongs).distinctBy { it.id } else visibleSongs
        base.sortedByDescending { it.createdAt }
    }

    val overview = remember(
        favoriteSongs,
        mostPlayedSongs,
        savedArtists,
        downloadedSongs,
        cachedAudioEntries,
        distinctLyricsSongCount,
        lyricsVersionCount,
    ) {
        SimpLibraryOverview(
            favorite = SimpCollectionPreview(
                count = favoriteSongs.size,
                artworks = favoriteSongs.take(3).map { it.toArtworkPreview() },
            ),
            mostPlayed = SimpCollectionPreview(
                count = mostPlayedSongs.size,
                artworks = mostPlayedSongs.take(3).map { it.toArtworkPreview() },
            ),
            savedArtists = SimpCollectionPreview(
                count = savedArtists.size,
                artworks = savedArtists.take(2).map {
                    com.gratia.music.ui.components.SimpArtworkPreview(
                        path = null,
                        title = it.name,
                        artist = it.name,
                        fallbackUrl = it.artworkUrl,
                    )
                },
            ),
            downloaded = SimpCollectionPreview(
                count = downloadedSongs.size,
                artworks = downloadedSongs.take(2).map { it.toArtworkPreview() },
            ),
            cached = SimpOfflineCachePreview(
                cachedAudioCount = cachedAudioEntries.size,
                cachedAudioBytes = cachedAudioEntries.sumOf { it.cachedBytes },
                distinctLyricsSongCount = distinctLyricsSongCount,
                lyricsVersionCount = lyricsVersionCount,
                artworks = cachedAudioEntries.take(2).map { entry ->
                    com.gratia.music.ui.components.SimpArtworkPreview(
                        path = entry.coverArtPath ?: entry.artworkUrl,
                        title = entry.title,
                        artist = entry.artist,
                        fallbackUrl = entry.artworkUrl,
                    )
                },
            ),
        )
    }

    val homeListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val playlistsGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val songsListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val albumsGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val artistsListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val savedListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val foldersListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val genresListState = androidx.compose.foundation.lazy.rememberLazyListState()

    val selectionState = rememberSimpSongSelectionState()
    var showSelectionSheet by remember { mutableStateOf(false) }
    var showPlaylistPickerForSelection by remember { mutableStateOf(false) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by rememberSaveable { mutableStateOf(LibrarySortMode.RECENT) }

    val songLookup = remember(allSongs) { allSongs.associateBy { it.id } }

    val notifyOfflineRemoteBlocked: () -> Unit = {
        scope.launch {
            snackbarHostState.showSnackbar("Offline mode active — connect to open remote artist or album pages")
        }
    }

    ScaffoldContainer(
        selectionState = selectionState,
        allVisibleSongIdsForSelection = {
            when (currentChip) {
                LibraryChip.SONGS -> visibleSongs.map { it.id }
                else -> recentlyAddedSongs.take(25).map { it.id }
            }
        },
        onOpenSelectionActions = { showSelectionSheet = true },
        currentChip = currentChip,
        isEffectiveOffline = isEffectiveOffline,
        onSelectChip = {
            onSelectChip(it)
            selectionState.exit()
        },
    ) { contentPadding ->
        when (currentChip) {
            LibraryChip.YOUR_LIBRARY -> {
                    LazyColumn(
                        state = homeListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = contentPadding.calculateTopPadding(),
                            bottom = LocalBottomPadding.current + 36.dp,
                        ),
                    ) {
                        item(key = "tiling", contentType = "library_tiling") {
                            SimpLibraryTilingBox(
                                overview = overview,
                                onOpenFavorites = { onOpenDetail(LibraryDetailView.FAVORITES) },
                                onOpenStats = onNavigateToStats,
                                onOpenSavedArtists = { onSelectChip(LibraryChip.SAVED) },
                                onOpenMostPlayed = { onOpenDetail(LibraryDetailView.MOST_PLAYED) },
                                onOpenDownloads = { onOpenDetail(LibraryDetailView.DOWNLOADS) },
                                onOpenOfflineCache = {
                                    onOpenDetail(LibraryDetailView.OFFLINE_CACHE)
                                },
                            )
                        }

                        if (mostPlayedSongs.isNotEmpty()) {
                            item(key = "most_played_shelf", contentType = "horizontal_shelf") {
                                SectionHeaderRow(
                                    title = "Most Played",
                                    actionLabel = "See all",
                                    onAction = { onOpenDetail(LibraryDetailView.MOST_PLAYED) },
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(mostPlayedSongs.take(12), key = { "mp_${it.id}" }, contentType = { "square_tile" }) { song ->
                                        SquareTrackTile(
                                            song = song,
                                            subtitle = song.artist,
                                            onClick = {
                                                playerViewModel.playSong(song, mostPlayedSongs, origin = PlaybackOrigin.LIBRARY)
                                            },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                            }
                        }

                        if (recentlyAddedSongs.isNotEmpty()) {
                            item(key = "recently_added_header", contentType = "section_header") {
                                SectionHeaderRow(
                                    title = if (isEffectiveOffline) "Playable Offline" else "Recently Added",
                                    actionLabel = if (visibleSongs.size > recentlyAddedSongs.size) "See all" else null,
                                    onAction = {
                                        sortMode = LibrarySortMode.RECENT
                                        onSelectChip(LibraryChip.SONGS)
                                    },
                                )
                            }
                            itemsIndexed(recentlyAddedSongs.take(25), key = { _, s -> "recent_${s.id}" }, contentType = { _, _ -> "song_row" }) { index, song ->
                                SelectableLibrarySongRow(
                                    song = song,
                                    index = index,
                                    isActive = currentSong?.id == song.id,
                                    isPlaying = currentSong?.id == song.id && isPlaying,
                                    selectionState = selectionState,
                                    onPlay = {
                                        playerViewModel.playSong(song, recentlyAddedSongs, origin = PlaybackOrigin.LIBRARY)
                                    },
                                )
                            }
                        }

                        if (localSongs.isNotEmpty()) {
                            item(key = "on_device_section_card") {
                                SectionHeaderRow(
                                    title = "On Device",
                                    actionLabel = "See all",
                                    onAction = { onOpenDetail(LibraryDetailView.LOCAL_MUSIC) },
                                )
                                com.gratia.music.ui.glass.LiquidGlassSurface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    preset = com.gratia.music.ui.glass.GlassPreset.PANEL_CARD,
                                    useBackdropCapture = false,
                                    normalBackgroundColor = GratiaTheme.colors.surface,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onOpenDetail(LibraryDetailView.LOCAL_MUSIC) }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(GratiaTheme.colors.accent.copy(alpha = 0.14f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Folder,
                                                contentDescription = null,
                                                tint = GratiaTheme.colors.accent,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = "Local audio files",
                                                fontFamily = SpaceGrotesk,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 15.sp,
                                                color = GratiaTheme.colors.textPrimary,
                                            )
                                            Text(
                                                text = "${pluralLabel(localSongs.size, "track", "tracks")} scanned from storage",
                                                fontFamily = Inter,
                                                fontSize = 12.sp,
                                                color = GratiaTheme.colors.textSecondary,
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "Open On Device tracks",
                                            tint = GratiaTheme.colors.textSecondary,
                                            modifier = Modifier
                                                .size(18.dp)
                                                .padding(start = 2.dp),
                                        )
                                    }
                                }
                            }
                        } else if (playlists.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty()) {
                            item(key = "empty_library") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 28.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    EmptyStateView(
                                        icon = Icons.Default.MusicNote,
                                        headline = if (isEffectiveOffline) "No Offline Audio Available" else "Your Library is Empty",
                                        description = if (isEffectiveOffline) {
                                            "Connect to stream or scan local audio files already on this device."
                                        } else {
                                            "Scan local files on your device or save playlists, artists, and downloads to see them here."
                                        },
                                        actionLabel = "Scan Local Music",
                                        onActionClick = onNavigateToLibrarySync,
                                    )
                                }
                            }
                        }
                    }
                }

                LibraryChip.PLAYLISTS -> {
                    PlaylistsTabGrid(
                        playlists = playlists,
                        gridState = playlistsGridState,
                        topPadding = contentPadding.calculateTopPadding(),
                        onCreatePlaylist = { showCreatePlaylistDialog = true },
                        onOpenPlaylist = onNavigateToPlaylist,
                    )
                }

                LibraryChip.SONGS -> {
                    val filteredSorted by produceState(
                        initialValue = if (visibleSongs.size <= 80) filterAndSortSongs(visibleSongs, searchQuery, sortMode) else emptyList(),
                        key1 = visibleSongs,
                        key2 = searchQuery,
                        key3 = sortMode,
                    ) {
                        value = if (visibleSongs.size <= 80) {
                            filterAndSortSongs(visibleSongs, searchQuery, sortMode)
                        } else {
                            withContext(Dispatchers.Default) {
                                filterAndSortSongs(visibleSongs, searchQuery, sortMode)
                            }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = contentPadding.calculateTopPadding()),
                    ) {
                        LibrarySearchAndSortBar(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            sortMode = sortMode,
                            onSortChange = { sortMode = it },
                            placeholder = "Search ${visibleSongs.size} songs",
                        )
                        if (filteredSorted.isEmpty()) {
                            EmptyStateView(
                                icon = Icons.Default.MusicNote,
                                headline = if (searchQuery.isNotBlank()) "No Matching Songs" else if (isEffectiveOffline) "No Offline Songs" else "No Songs Yet",
                                description = if (searchQuery.isNotBlank()) "Try a different song, artist, or album keyword." else "Import local files or download tracks for offline playback.",
                            )
                        } else {
                            LazyColumn(
                                state = songsListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = LocalBottomPadding.current + 36.dp),
                            ) {
                                itemsIndexed(filteredSorted, key = { _, s -> "all_${s.id}" }, contentType = { _, _ -> "song_row" }) { index, song ->
                                    SelectableLibrarySongRow(
                                        song = song,
                                        index = index,
                                        isActive = currentSong?.id == song.id,
                                        isPlaying = currentSong?.id == song.id && isPlaying,
                                        selectionState = selectionState,
                                        onPlay = {
                                            playerViewModel.playSong(song, filteredSorted, origin = PlaybackOrigin.LIBRARY)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                LibraryChip.ALBUMS -> {
                    AlbumsTabContent(
                        songs = visibleSongs,
                        gridState = albumsGridState,
                        topPadding = contentPadding.calculateTopPadding(),
                        searchQuery = searchQuery,
                        onQueryChange = { searchQuery = it },
                        onNavigateToAlbum = onNavigateToAlbum,
                    )
                }

                LibraryChip.ARTISTS -> {
                    ArtistsTabContent(
                        songs = visibleSongs,
                        listState = artistsListState,
                        topPadding = contentPadding.calculateTopPadding(),
                        searchQuery = searchQuery,
                        onQueryChange = { searchQuery = it },
                        onNavigateToArtist = onNavigateToArtist,
                    )
                }

                LibraryChip.SAVED -> {
                    SavedCatalogTabContent(
                        savedArtists = savedArtists,
                        savedAlbums = savedAlbums,
                        listState = savedListState,
                        isEffectiveOffline = isEffectiveOffline,
                        topPadding = contentPadding.calculateTopPadding(),
                        onOpenArtist = { artist ->
                            if (isEffectiveOffline) notifyOfflineRemoteBlocked() else onNavigateToRemoteArtist(artist.remoteId)
                        },
                        onOpenAlbum = { album ->
                            if (isEffectiveOffline) notifyOfflineRemoteBlocked() else onNavigateToRemoteAlbum(album.remoteId)
                        },
                        onRemoveArtist = { remoteId ->
                            scope.launch(Dispatchers.IO) { SavedArtistRepository(savedArtistDao).unsave(remoteId) }
                        },
                        onRemoveAlbum = { remoteId ->
                            scope.launch(Dispatchers.IO) { SavedAlbumRepository(savedAlbumDao).unsave(remoteId) }
                        },
                    )
                }

                LibraryChip.FOLDERS -> {
                    FoldersTabContent(
                        songs = localSongs,
                        listState = foldersListState,
                        topPadding = contentPadding.calculateTopPadding(),
                        onNavigateToFolder = onNavigateToFolder,
                    )
                }

                LibraryChip.GENRES -> {
                    GenresTabContent(
                        songs = visibleSongs,
                        listState = genresListState,
                        topPadding = contentPadding.calculateTopPadding(),
                        onOpenGenre = onNavigateToGenre,
                        onPlayGenre = { genreSongs ->
                            genreSongs.firstOrNull()?.let { first ->
                                playerViewModel.playSong(first, genreSongs, origin = PlaybackOrigin.LIBRARY)
                            }
                        },
                    )
                }
        }
    }

    if (showSelectionSheet) {
        SimpSelectedSongsBottomSheet(
            count = selectionState.count,
            onDismiss = { showSelectionSheet = false },
            onPlayNext = {
                selectionState.selected.asReversed().mapNotNull(songLookup::get).forEach(playerViewModel::playNext)
                selectionState.exit()
            },
            onAddToQueue = {
                selectionState.selected.mapNotNull(songLookup::get).forEach(playerViewModel::addToQueue)
                selectionState.exit()
            },
            onAddToPlaylist = { showPlaylistPickerForSelection = true },
            onToggleFavorite = {
                val chosen = selectionState.selected.mapNotNull(songLookup::get)
                var addedCount = 0
                chosen.forEach { song ->
                    if (!song.isFavorite && !favoriteIds.contains(song.id)) {
                        playerViewModel.toggleFavorite(song)
                        addedCount++
                    }
                }
                selectionState.exit()
                scope.launch {
                    val msg = if (addedCount > 0) {
                        "Added ${pluralLabel(addedCount, "song", "songs")} to Favorites"
                    } else {
                        "Selected songs are already in Favorites"
                    }
                    snackbarHostState.showSnackbar(msg)
                }
            },
        )
    }

    if (showPlaylistPickerForSelection) {
        val selectedSongs = selectionState.selected.mapNotNull(songLookup::get)
        BatchAddToPlaylistDialog(
            playlists = playlists,
            onDismiss = { showPlaylistPickerForSelection = false },
            onSelectPlaylist = { playlist ->
                scope.launch(Dispatchers.IO) {
                    selectedSongs.forEach { song ->
                        playlistDao.insertPlaylistSong(song)
                        playlistDao.addSongToPlaylist(PlaylistSongCrossRef(playlistId = playlist.id, songId = song.id))
                    }
                }
                showPlaylistPickerForSelection = false
                selectionState.exit()
                scope.launch {
                    snackbarHostState.showSnackbar("Added ${pluralLabel(selectedSongs.size, "song", "songs")} to ${playlist.name}")
                }
            },
        )
    }

    if (showCreatePlaylistDialog) {
        val navController = LocalNavController.current
        com.gratia.music.ui.components.PlaylistEditorSheet(
            initialSong = null,
            onDismiss = { showCreatePlaylistDialog = false },
            onSave = { name, description, uri ->
                val trimmed = name.trim()
                val newId = UUID.randomUUID().toString()
                scope.launch {
                    val savedCover = uri?.let {
                        withContext(Dispatchers.IO) {
                            com.gratia.music.ui.components.PlaylistCoverStorage.persistCustomCover(context, newId, it)
                        }
                    }
                    withContext(Dispatchers.IO) {
                        val now = System.currentTimeMillis()
                        playlistDao.insertPlaylist(
                            PlaylistEntity(
                                id = newId,
                                name = trimmed,
                                description = description.ifBlank { null },
                                coverArtUri = savedCover,
                                createdAt = now,
                                updatedAt = now,
                            )
                        )
                    }
                    showCreatePlaylistDialog = false
                    snackbarHostState.showSnackbar("Playlist '$trimmed' created")
                }
            },
            onAddMusic = { name, description, uri ->
                val trimmed = name.trim()
                val newId = UUID.randomUUID().toString()
                scope.launch {
                    val savedCover = uri?.let {
                        withContext(Dispatchers.IO) {
                            com.gratia.music.ui.components.PlaylistCoverStorage.persistCustomCover(context, newId, it)
                        }
                    }
                    withContext(Dispatchers.IO) {
                        val now = System.currentTimeMillis()
                        playlistDao.insertPlaylist(
                            PlaylistEntity(
                                id = newId,
                                name = trimmed,
                                description = description.ifBlank { null },
                                coverArtUri = savedCover,
                                createdAt = now,
                                updatedAt = now,
                            )
                        )
                    }
                    showCreatePlaylistDialog = false
                    navController.navigate("playlist/$newId?addMusic=true")
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScaffoldContainer(
    selectionState: com.gratia.music.ui.components.SimpSongSelectionState,
    allVisibleSongIdsForSelection: () -> List<String>,
    onOpenSelectionActions: () -> Unit,
    currentChip: LibraryChip,
    isEffectiveOffline: Boolean,
    onSelectChip: (LibraryChip) -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val isTabActive = com.gratia.music.ui.LocalIsTabActive.current
    BackHandler(enabled = isTabActive && selectionState.isActive) {
        selectionState.exit()
    }
    val chipScroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background),
    ) {
        TopAppBar(
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Library",
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp,
                        color = GratiaTheme.colors.textPrimary,
                    )
                    if (isEffectiveOffline) {
                        Surface(
                            color = GratiaTheme.colors.surface,
                            shape = CircleShape,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WifiOff,
                                    contentDescription = "Offline",
                                    tint = GratiaTheme.colors.textSecondary,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = "Offline",
                                    fontFamily = Inter,
                                    fontSize = 11.sp,
                                    color = GratiaTheme.colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = GratiaTheme.colors.background),
        )

        AnimatedVisibility(visible = selectionState.isActive) {
            SimpSongSelectionTopAppBar(
                state = selectionState,
                onSelectAll = { selectionState.toggleSelectAll(allVisibleSongIdsForSelection()) },
                onOpenActions = onOpenSelectionActions,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(chipScroll)
                .padding(horizontal = 16.dp)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LibraryChip.entries.forEach { chip ->
                SimpChip(
                    isSelected = chip == currentChip,
                    text = chip.label,
                    onClick = { onSelectChip(chip) },
                )
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            content(PaddingValues(top = 0.dp))
        }
    }
}

@Composable
private fun SelectableLibrarySongRow(
    song: SongEntity,
    index: Int,
    isActive: Boolean,
    isPlaying: Boolean,
    selectionState: com.gratia.music.ui.components.SimpSongSelectionState,
    onPlay: () -> Unit,
) {
    val selected = selectionState.isSelected(song.id)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(GratiaTheme.colors.accent.copy(alpha = 0.10f)) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionState.isActive) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = if (selected) "Selected" else "Select",
                tint = if (selected) GratiaTheme.colors.accent else GratiaTheme.colors.textSecondary.copy(alpha = 0.35f),
                modifier = Modifier
                    .padding(start = 16.dp)
                    .size(20.dp),
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            SongRow(
                song = song,
                index = index,
                isActive = isActive,
                isPlaying = isPlaying,
                onClick = {
                    if (selectionState.isActive) {
                        selectionState.toggle(song.id)
                    } else {
                        onPlay()
                    }
                },
                onLongClick = { selectionState.start(song.id) },
            )
        }
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontFamily = SpaceGrotesk,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = GratiaTheme.colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                colors = ButtonDefaults.textButtonColors(contentColor = GratiaTheme.colors.accent),
            ) {
                Text(actionLabel, fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun SquareTrackTile(
    song: SongEntity,
    subtitle: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(142.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        CoverArtImage(
            coverArtPath = song.coverArtPath ?: song.artworkUrl,
            title = song.title,
            artist = song.artist,
            size = 134.dp,
            cornerRadius = 12.dp,
            fallbackUrl = song.artworkUrl,
            coverSource = song.coverSource,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = song.title,
            fontFamily = SpaceGrotesk,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = GratiaTheme.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            fontFamily = Inter,
            fontSize = 11.sp,
            color = GratiaTheme.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlaylistsTabGrid(
    playlists: List<PlaylistEntity>,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    topPadding: Dp,
    onCreatePlaylist: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    val playlistDao = remember { GratiaApp.instance.database.playlistDao() }
    LazyVerticalGrid(
        state = gridState,
        columns = SimpLibraryGridCells,
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = topPadding + 6.dp,
            bottom = LocalBottomPadding.current + 36.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "create_playlist", contentType = "create_playlist") {
            SimpCreatePlaylistGridTile(onClick = onCreatePlaylist)
        }
        items(playlists, key = { it.id }, contentType = { "playlist_tile" }) { playlist ->
            val songs by remember(playlist.id) {
                playlistDao.getSongsForPlaylist(playlist.id)
            }.collectAsState(initial = emptyList())
            SimpGridTile(
                title = playlist.name,
                subtitle = pluralLabel(songs.size, "song", "songs"),
                artwork = null,
                circular = false,
                onClick = { onOpenPlaylist(playlist.id) },
                artworkContent = {
                    com.gratia.music.ui.components.PlaylistArtwork(
                        playlist = playlist,
                        songs = songs,
                        size = null,
                        cornerRadius = 12.dp,
                        sizePx = com.gratia.music.ui.components.MEDIUM_ARTWORK_PX,
                    )
                },
            )
        }
    }
}

private fun groupLibraryAlbums(songs: List<SongEntity>, searchQuery: String): List<AlbumSummary> {
    val list = songs
        .filter { !it.album.isNullOrBlank() }
        .groupBy { it.album!!.trim() }
        .map { (albumName, tracks) ->
            AlbumSummary(
                name = albumName,
                artist = tracks.firstOrNull()?.artist.orEmpty(),
                tracks = tracks,
                coverSong = tracks.firstOrNull { it.coverArtPath != null || it.artworkUrl != null } ?: tracks.first(),
            )
        }
        .sortedBy { it.name.lowercase() }
    return if (searchQuery.isBlank()) list
    else list.filter { it.name.contains(searchQuery, ignoreCase = true) || it.artist.contains(searchQuery, ignoreCase = true) }
}

private fun groupLibraryArtists(songs: List<SongEntity>, searchQuery: String): List<ArtistSummary> {
    val grouped = linkedMapOf<String, Pair<String, MutableList<SongEntity>>>()
    songs.forEach { song ->
        ArtistParser.parseArtists(song)
            .forEach { artistName ->
                val key = ArtistParser.normalizeIdentity(artistName)
                if (key.isNotEmpty()) {
                    grouped.getOrPut(key) { artistName to mutableListOf() }.second.add(song)
                }
            }
    }
    val list = grouped.values
        .map { (name, list) ->
            ArtistSummary(
                name = name,
                songCount = list.size,
                // Never show album cover art as an artist portrait; ArtistRowImage resolves real artist art or shows a consistent placeholder.
                fallbackCover = null,
            )
        }
        .sortedBy { it.name.lowercase() }
    return if (searchQuery.isBlank()) list
    else list.filter { it.name.contains(searchQuery, ignoreCase = true) }
}

@Composable
private fun AlbumsTabContent(
    songs: List<SongEntity>,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    topPadding: Dp,
    searchQuery: String,
    onQueryChange: (String) -> Unit,
    onNavigateToAlbum: (String) -> Unit,
) {
    val grouped by produceState(
        initialValue = if (songs.size <= 80) groupLibraryAlbums(songs, searchQuery) else emptyList(),
        key1 = songs,
        key2 = searchQuery,
    ) {
        value = if (songs.size <= 80) {
            groupLibraryAlbums(songs, searchQuery)
        } else {
            withContext(Dispatchers.Default) { groupLibraryAlbums(songs, searchQuery) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding),
    ) {
        InlineSearchField(searchQuery, onQueryChange, "Search albums")
        if (grouped.isEmpty()) {
            EmptyStateView(
                icon = Icons.Default.Album,
                headline = "No Albums",
                description = "Albums from playable library tracks will appear here.",
            )
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = SimpLibraryGridCells,
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 8.dp,
                    bottom = LocalBottomPadding.current + 36.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(grouped, key = { it.name }, contentType = { "album_tile" }) { album ->
                    SimpGridTile(
                        title = album.name,
                        subtitle = "${album.artist} · ${pluralLabel(album.tracks.size, "song", "songs")}",
                        artwork = album.coverSong.toArtworkPreview(),
                        circular = false,
                        onClick = { onNavigateToAlbum(album.name) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtistsTabContent(
    songs: List<SongEntity>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    topPadding: Dp,
    searchQuery: String,
    onQueryChange: (String) -> Unit,
    onNavigateToArtist: (String) -> Unit,
) {
    val artists by produceState(
        initialValue = if (songs.size <= 80) groupLibraryArtists(songs, searchQuery) else emptyList(),
        key1 = songs,
        key2 = searchQuery,
    ) {
        value = if (songs.size <= 80) {
            groupLibraryArtists(songs, searchQuery)
        } else {
            withContext(Dispatchers.Default) { groupLibraryArtists(songs, searchQuery) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding),
    ) {
        InlineSearchField(searchQuery, onQueryChange, "Search artists")
        if (artists.isEmpty()) {
            EmptyStateView(
                icon = Icons.Default.AudioFile,
                headline = "No Artists",
                description = "Artists from your library tracks will appear here.",
            )
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    horizontal = 16.dp,
                    vertical = 8.dp,
                ),
            ) {
                items(artists, key = { it.name }, contentType = { "artist_row" }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onNavigateToArtist(item.name) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ArtistRowImage(
                            artistName = item.name,
                            fallbackPath = item.fallbackCover,
                            size = 52.dp,
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                fontFamily = SpaceGrotesk,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = GratiaTheme.colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = pluralLabel(item.songCount, "song", "songs"),
                                fontFamily = Inter,
                                fontSize = 12.sp,
                                color = GratiaTheme.colors.textSecondary,
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(LocalBottomPadding.current + 36.dp)) }
            }
        }
    }
}

@Composable
private fun SavedCatalogTabContent(
    savedArtists: List<SavedArtistEntity>,
    savedAlbums: List<SavedAlbumEntity>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    isEffectiveOffline: Boolean,
    topPadding: Dp,
    onOpenArtist: (SavedArtistEntity) -> Unit,
    onOpenAlbum: (SavedAlbumEntity) -> Unit,
    onRemoveArtist: (String) -> Unit,
    onRemoveAlbum: (String) -> Unit,
) {
    if (savedArtists.isEmpty() && savedAlbums.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
            EmptyStateView(
                icon = Icons.Default.Album,
                headline = "Nothing Saved Yet",
                description = "Save remote artists or albums from Explore and Search to find them quickly here.",
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topPadding + 4.dp,
            bottom = LocalBottomPadding.current + 36.dp,
        ),
    ) {
        if (savedArtists.isNotEmpty()) {
            item(key = "saved_artists_hdr") {
                SectionHeaderRow(title = "Saved Artists (${savedArtists.size})")
            }
            items(savedArtists, key = { "sa_${it.remoteId}" }) { artist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenArtist(artist) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtistRowImage(
                        artistName = artist.name,
                        fallbackPath = artist.artworkUrl,
                        size = 52.dp,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = artist.name,
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = GratiaTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (isEffectiveOffline) "Saved artist · Connect to open" else "Saved artist",
                            fontFamily = Inter,
                            fontSize = 12.sp,
                            color = GratiaTheme.colors.textSecondary,
                        )
                    }
                    IconButton(onClick = { onRemoveArtist(artist.remoteId) }) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Remove saved artist",
                            tint = GratiaTheme.colors.textSecondary,
                        )
                    }
                }
            }
        }

        if (savedAlbums.isNotEmpty()) {
            item(key = "saved_albums_hdr") {
                SectionHeaderRow(title = "Saved Albums (${savedAlbums.size})")
            }
            items(savedAlbums, key = { "salb_${it.remoteId}" }) { album ->
                val artistLabel = album.artistName ?: "Album"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenAlbum(album) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoverArtImage(
                        coverArtPath = album.artworkUrl,
                        title = album.title,
                        artist = artistLabel,
                        size = 52.dp,
                        cornerRadius = 10.dp,
                        fallbackUrl = album.artworkUrl,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = album.title,
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = GratiaTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (isEffectiveOffline) "$artistLabel · Offline" else artistLabel,
                            fontFamily = Inter,
                            fontSize = 12.sp,
                            color = GratiaTheme.colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { onRemoveAlbum(album.remoteId) }) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Remove saved album",
                            tint = GratiaTheme.colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FoldersTabContent(
    songs: List<SongEntity>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    topPadding: Dp,
    onNavigateToFolder: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val songRepo = remember { SongRepository(GratiaApp.instance.database.songDao()) }
    val audioPermission = remember { com.gratia.music.ui.onboarding.PermissionManager.localAudioPermission() }
    var hasAudioPermission by remember {
        mutableStateOf(
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                audioPermission
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }
    var scanning by remember { mutableStateOf(false) }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        hasAudioPermission = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            audioPermission
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPermission = granted
        if (granted && !scanning) {
            scope.launch {
                scanning = true
                try {
                    com.gratia.music.data.scan.MediaStoreScanner.scanLocalMusic(context, songRepo)
                } finally {
                    scanning = false
                }
            }
        }
    }

    val folders = remember(songs) {
        songs
            .mapNotNull { it.storagePath?.let { path -> File(path).parentFile?.absolutePath }?.let { dir -> dir to it } }
            .groupBy { it.first }
            .map { (path, entries) -> FolderSummary(path, File(path).name.ifBlank { path }, entries.size) }
            .sortedBy { it.name.lowercase() }
    }
    if (folders.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
            EmptyStateView(
                icon = Icons.Default.Folder,
                headline = if (!hasAudioPermission) "Allow Local Music Access" else "No Local Folders",
                description = if (!hasAudioPermission) {
                    "Grant audio permission to browse folders containing local music files."
                } else {
                    "Folders containing scanned local audio files will appear here."
                },
                actionLabel = when {
                    scanning -> "Scanning..."
                    !hasAudioPermission -> "Allow & Scan"
                    else -> "Scan Device"
                },
                onActionClick = {
                    if (scanning) return@EmptyStateView
                    if (!hasAudioPermission) {
                        permissionLauncher.launch(audioPermission)
                    } else {
                        scope.launch {
                            scanning = true
                            try {
                                com.gratia.music.data.scan.MediaStoreScanner.scanLocalMusic(context, songRepo)
                            } finally {
                                scanning = false
                            }
                        }
                    }
                }
            )
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topPadding + 4.dp,
            bottom = LocalBottomPadding.current + 36.dp,
        ),
    ) {
        items(folders, key = { it.path }) { folder ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToFolder(folder.path) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = null,
                    tint = GratiaTheme.colors.accent,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = folder.name,
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = GratiaTheme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${folder.trackCount} tracks · ${folder.path}",
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun GenresTabContent(
    songs: List<SongEntity>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    topPadding: Dp,
    onOpenGenre: (String) -> Unit,
    onPlayGenre: (List<SongEntity>) -> Unit,
) {
    val genres = remember(songs) {
        com.gratia.music.data.metadata.GenreNormalizer.groupSongsByGenre(songs)
    }
    if (genres.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(top = topPadding)) {
            EmptyStateView(
                icon = Icons.Default.MusicNote,
                headline = "No Genres Found",
                description = "Your library tracks do not have genre metadata yet. Tagged local files or synced metadata will automatically organize here.",
            )
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = topPadding + 4.dp,
            bottom = LocalBottomPadding.current + 36.dp,
        ),
    ) {
        items(genres, key = { it.first }) { (genre, trackList) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenGenre(genre) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onPlayGenre(trackList) },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play $genre",
                        tint = GratiaTheme.colors.accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = genre,
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = GratiaTheme.colors.textPrimary,
                    )
                    Text(
                        text = pluralLabel(trackList.size, "track", "tracks"),
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryDetailScreen(
    detail: LibraryDetailView,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenDownloads: () -> Unit,
    onNavigateToAlbum: (String) -> Unit,
    onNavigateToArtist: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = LocalSnackbarHostState.current
    val db = remember { GratiaApp.instance.database }
    val songRepo = remember { SongRepository(db.songDao()) }
    val lyricsDao = remember { db.lyricsDao() }
    val playlistDao = remember { db.playlistDao() }
    val playbackAudioCache = remember { com.gratia.music.player.PlaybackAudioCache.getInstance(context) }

    val allSongs by songRepo.getAllSongs().collectAsState(initial = emptyList())
    val playlists by playlistDao.getAllPlaylists().collectAsState(initial = emptyList())
    val favoriteIds by playerViewModel.favoriteSongIds.collectAsState()
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val cachedEntries by playbackAudioCache.observeVerifiedCachedSongs().collectAsState(initial = emptyList())
    val cachedSongEntities = remember(cachedEntries) { cachedEntries.map { it.toSongEntity() } }
    var showClearCacheConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(detail) {
        when (detail) {
            LibraryDetailView.OFFLINE_CACHE -> playbackAudioCache.runMaintenance()
            LibraryDetailView.DOWNLOADS -> GratiaApp.instance.downloadManager.reconcileDownloads()
            else -> Unit
        }
    }

    val tracksForView by produceState(
        initialValue = emptyList<SongEntity>(),
        key1 = detail,
        key2 = allSongs,
        key3 = favoriteIds,
    ) {
        value = withContext(Dispatchers.IO) {
            when (detail) {
                LibraryDetailView.FAVORITES -> allSongs.filter { it.isFavorite || favoriteIds.contains(it.id) }
                LibraryDetailView.DOWNLOADS -> allSongs.filter { it.isDownloaded && LocalAudioAvailability.isAudioPlayableOffline(it, context) }.sortedByDescending { it.updatedAt }
                LibraryDetailView.MOST_PLAYED -> allSongs.filter { it.playCount > 0 }.sortedByDescending { it.playCount }
                LibraryDetailView.LOCAL_MUSIC -> allSongs.filter { it.isLocalTrack() && LocalAudioAvailability.isAudioPlayableOffline(it, context) }
                else -> emptyList()
            }
        }
    }

    val title = when (detail) {
        LibraryDetailView.FAVORITES -> "Favorites"
        LibraryDetailView.DOWNLOADS -> "Downloaded"
        LibraryDetailView.MOST_PLAYED -> "Most Played"
        LibraryDetailView.OFFLINE_CACHE -> "Cached"
        LibraryDetailView.LOCAL_MUSIC -> "On Device"
        LibraryDetailView.NONE -> "Library"
    }

    val selectionState = rememberSimpSongSelectionState()
    var showSelectionSheet by remember { mutableStateOf(false) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    val songLookup = remember(allSongs) { allSongs.associateBy { it.id } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding(),
    ) {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = GratiaTheme.colors.textPrimary,
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = GratiaTheme.colors.textPrimary,
                    )
                }
            },
            actions = {
                if (detail == LibraryDetailView.OFFLINE_CACHE && cachedEntries.isNotEmpty()) {
                    TextButton(onClick = { showClearCacheConfirm = true }) {
                        Text(
                            text = "Clear Cache",
                            fontFamily = Inter,
                            fontWeight = FontWeight.SemiBold,
                            color = GratiaTheme.colors.error,
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = GratiaTheme.colors.background),
        )

        AnimatedVisibility(visible = selectionState.isActive) {
            SimpSongSelectionTopAppBar(
                state = selectionState,
                onSelectAll = { selectionState.toggleSelectAll(tracksForView.map { it.id }) },
                onOpenActions = { showSelectionSheet = true },
            )
        }

        if (detail == LibraryDetailView.OFFLINE_CACHE) {
            if (cachedEntries.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyStateView(
                        icon = Icons.Default.AudioFile,
                        headline = "No Cached Songs",
                        description = "Songs you play while streaming are temporarily cached here for smoother replay. Explicitly downloaded tracks remain in Downloaded.",
                    )
                }
            } else {
                val totalCachedBytes = remember(cachedEntries) { cachedEntries.sumOf { it.cachedBytes } }
                val totalFormatted = Formatter.formatFileSize(context, totalCachedBytes)
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = LocalBottomPadding.current + 36.dp),
                ) {
                    item(key = "cached_summary") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${pluralLabel(cachedEntries.size, "cached song", "cached songs")} · $totalFormatted",
                                fontFamily = Inter,
                                fontSize = 13.sp,
                                color = GratiaTheme.colors.textSecondary,
                            )
                            Text(
                                text = "15-day retention",
                                fontFamily = Inter,
                                fontSize = 12.sp,
                                color = GratiaTheme.colors.textSecondary,
                            )
                        }
                        HorizontalDivider(color = GratiaTheme.colors.glassBorder.copy(alpha = 0.4f))
                    }
                    items(cachedEntries, key = { it.songId }) { entry ->
                        val sizeText = Formatter.formatShortFileSize(context, entry.cachedBytes)
                        val relTime = android.text.format.DateUtils.getRelativeTimeSpanString(
                            entry.lastAccessedAt,
                            System.currentTimeMillis(),
                            android.text.format.DateUtils.MINUTE_IN_MILLIS,
                        ).toString()
                        val isRowActive = currentSong?.id == entry.songId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    playerViewModel.playSong(
                                        entry.toSongEntity(),
                                        cachedSongEntities,
                                        origin = PlaybackOrigin.LIBRARY,
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverArtImage(
                                coverArtPath = entry.coverArtPath ?: entry.artworkUrl,
                                fallbackUrl = entry.artworkUrl,
                                title = entry.title,
                                artist = entry.artist,
                                size = 50.dp,
                                cornerRadius = 8.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.title,
                                    fontFamily = SpaceGrotesk,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    color = if (isRowActive) GratiaTheme.colors.accent else GratiaTheme.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${entry.artist} · Cached · $sizeText · $relTime",
                                    fontFamily = Inter,
                                    fontSize = 12.sp,
                                    color = GratiaTheme.colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isRowActive) {
                                Spacer(Modifier.width(8.dp))
                                PlayingIndicator(isPaused = !isPlaying)
                            }
                        }
                    }
                }
            }
        } else if (tracksForView.isEmpty()) {
            EmptyStateView(
                icon = Icons.Default.MusicNote,
                headline = "No $title Tracks",
                description = when (detail) {
                    LibraryDetailView.FAVORITES -> "Mark songs with the star or heart button to see them here."
                    LibraryDetailView.DOWNLOADS -> "Download songs from search or playlists for offline playback."
                    LibraryDetailView.MOST_PLAYED -> "Tracks you listen to will rank here by real play count."
                    else -> "Scanned audio files on your device will appear here."
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = LocalBottomPadding.current + 36.dp),
            ) {
                itemsIndexed(tracksForView, key = { _, s -> "det_${detail.name}_${s.id}" }) { index, song ->
                    SelectableLibrarySongRow(
                        song = song,
                        index = index,
                        isActive = currentSong?.id == song.id,
                        isPlaying = currentSong?.id == song.id && isPlaying,
                        selectionState = selectionState,
                        onPlay = {
                            playerViewModel.playSong(song, tracksForView, origin = PlaybackOrigin.LIBRARY)
                        },
                    )
                }
            }
        }
    }

    if (showSelectionSheet) {
        SimpSelectedSongsBottomSheet(
            count = selectionState.count,
            onDismiss = { showSelectionSheet = false },
            onPlayNext = {
                selectionState.selected.asReversed().mapNotNull(songLookup::get).forEach(playerViewModel::playNext)
                selectionState.exit()
            },
            onAddToQueue = {
                selectionState.selected.mapNotNull(songLookup::get).forEach(playerViewModel::addToQueue)
                selectionState.exit()
            },
            onAddToPlaylist = { showPlaylistPicker = true },
            onToggleFavorite = {
                selectionState.selected.mapNotNull(songLookup::get).forEach { song ->
                    if (!song.isFavorite && !favoriteIds.contains(song.id)) {
                        playerViewModel.toggleFavorite(song)
                    }
                }
                selectionState.exit()
            },
        )
    }

    if (showPlaylistPicker) {
        val selectedSongs = selectionState.selected.mapNotNull(songLookup::get)
        BatchAddToPlaylistDialog(
            playlists = playlists,
            onDismiss = { showPlaylistPicker = false },
            onSelectPlaylist = { playlist ->
                scope.launch(Dispatchers.IO) {
                    selectedSongs.forEach { song ->
                        playlistDao.insertPlaylistSong(song)
                        playlistDao.addSongToPlaylist(PlaylistSongCrossRef(playlistId = playlist.id, songId = song.id))
                    }
                }
                showPlaylistPicker = false
                selectionState.exit()
            },
        )
    }

    if (showClearCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearCacheConfirm = false },
            title = {
                Text(
                    "Clear Playback Cache?",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    color = GratiaTheme.colors.textPrimary,
                )
            },
            text = {
                Text(
                    "This clears temporarily cached audio streams for replay. Your downloaded songs, local music, playlists, favorites, lyrics, and listening history will not be affected.",
                    fontFamily = Inter,
                    color = GratiaTheme.colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheConfirm = false
                        scope.launch {
                            playbackAudioCache.clearPlaybackCache()
                            snackbarHostState.showSnackbar("Cleared temporary playback cache")
                        }
                    },
                ) {
                    Text("Clear", color = GratiaTheme.colors.error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheConfirm = false }) {
                    Text("Cancel", color = GratiaTheme.colors.textSecondary)
                }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        )
    }
}

@Composable
private fun LibrarySearchAndSortBar(
    query: String,
    onQueryChange: (String) -> Unit,
    sortMode: LibrarySortMode,
    onSortChange: (LibrarySortMode) -> Unit,
    placeholder: String,
) {
    Column {
        InlineSearchField(query, onQueryChange, placeholder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LibrarySortMode.entries.forEach { mode ->
                SimpChip(
                    isSelected = mode == sortMode,
                    text = mode.label,
                    onClick = { onSortChange(mode) },
                )
            }
        }
    }
}

@Composable
private fun InlineSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text(placeholder, fontFamily = Inter, fontSize = 14.sp) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun BatchAddToPlaylistDialog(
    playlists: List<PlaylistEntity>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistEntity) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to Playlist", fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold) },
        text = {
            if (playlists.isEmpty()) {
                Text("Create a playlist in Library → Playlists first.", fontFamily = Inter)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(playlists, key = { it.id }) { playlist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectPlaylist(playlist) }
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = playlist.name,
                                fontFamily = Inter,
                                fontWeight = FontWeight.Medium,
                                color = GratiaTheme.colors.textPrimary,
                            )
                        }
                        HorizontalDivider(color = GratiaTheme.colors.glassBorder)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
        containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
    )
}

private fun filterAndSortSongs(
    songs: List<SongEntity>,
    query: String,
    sortMode: LibrarySortMode,
): List<SongEntity> {
    val filtered = if (query.isBlank()) songs else {
        songs.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.artist.contains(query, ignoreCase = true) ||
                (it.album?.contains(query, ignoreCase = true) == true)
        }
    }
    return when (sortMode) {
        LibrarySortMode.RECENT -> filtered.sortedByDescending { it.createdAt }
        LibrarySortMode.TITLE -> filtered.sortedBy { it.title.lowercase() }
        LibrarySortMode.ARTIST -> filtered.sortedBy { it.artist.lowercase() }
        LibrarySortMode.MOST_PLAYED -> filtered.sortedByDescending { it.playCount }
    }
}

private data class AlbumSummary(
    val name: String,
    val artist: String,
    val tracks: List<SongEntity>,
    val coverSong: SongEntity,
)

private data class ArtistSummary(
    val name: String,
    val songCount: Int,
    val fallbackCover: String?,
)

private data class FolderSummary(
    val path: String,
    val name: String,
    val trackCount: Int,
)

@Composable
fun ArtistRowImage(
    artistName: String,
    fallbackPath: String?,
    size: Dp,
) {
    val context = LocalContext.current
    val db = remember { GratiaApp.instance.database }
    val existingEntity by remember(artistName) { db.artistDao().getArtistByNameFlow(artistName) }
        .collectAsState(initial = null)
    val validLocalPicture = remember(existingEntity?.localPicturePath, context) {
        val raw = existingEntity?.localPicturePath
        if (com.gratia.music.data.repository.ArtistImageRetryPolicy.isLocalPictureReadable(context, raw)) raw else null
    }
    val entityPictureUrl = existingEntity?.pictureUrl?.takeIf { it.isNotBlank() }
    val genuineFallback = fallbackPath?.takeIf { it.isNotBlank() }
    val shouldResolveFromRepo = validLocalPicture == null &&
        entityPictureUrl == null &&
        genuineFallback == null
    val artistRepo = remember {
        com.gratia.music.data.repository.ArtistRepository(artistDao = db.artistDao())
    }
    LaunchedEffect(artistName, shouldResolveFromRepo) {
        if (shouldResolveFromRepo) {
            artistRepo.getArtistFlow(artistName).collect { }
        }
    }
    val resolvedModel = validLocalPicture
        ?: entityPictureUrl
        ?: genuineFallback

    CoverArtImage(
        coverArtPath = resolvedModel,
        title = artistName,
        artist = artistName,
        size = size,
        cornerRadius = size / 2,
        fallbackUrl = genuineFallback ?: entityPictureUrl,
    )
}
