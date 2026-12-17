package com.gratia.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.provider.RemotePlaylist
import com.gratia.music.provider.RemoteTrackMapper
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.components.AddToPlaylistSheet
import com.gratia.music.ui.components.CollectionDetailActions
import com.gratia.music.ui.components.CollectionDetailHeader
import com.gratia.music.ui.components.CollectionDetailHero
import com.gratia.music.ui.components.CollectionTrackRow
import com.gratia.music.ui.components.DetailPageSkeleton
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.SongMenuSheet
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A remote playlist, drawn as the same collection page as a local playlist.
 *
 * Same header, sleeve, title block, actions and track rows as the offline
 * collection page. The playlist's own artwork is the sleeve; its remote tracks
 * are text-only rows, because a remote track has no per-row artwork to show.
 */
@Composable
fun RemotePlaylistScreen(
    playlistId: String,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit,
    onNavigateToArtist: (String) -> Unit = {},
    onNavigateToAlbum: (String) -> Unit = {},
    /** Display title known from the point of navigation, shown before the fetch answers. */
    knownTitle: String? = null,
) {
    var playlist by remember { mutableStateOf<RemotePlaylist?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedSongForMenu by remember { mutableStateOf<SongEntity?>(null) }
    var showAddToPlaylistFor by remember { mutableStateOf<SongEntity?>(null) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(context) }
    val onlineDataEnabled by settingsDataStore.onlineDataEnabledFlow.collectAsState(initial = true)
    val isOnline by com.gratia.music.data.network.NetworkMonitor.isOnline.collectAsState()

    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val favoriteSongIds by playerViewModel.favoriteSongIds.collectAsState()

    LaunchedEffect(playlistId, isOnline, onlineDataEnabled) {
        if (com.gratia.music.data.local.LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)) {
            if (playlist == null) {
                error = if (!onlineDataEnabled) "Online data is disabled." else "You're offline. Connect to view this playlist."
            }
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        error = null
        try {
            val res = withContext(Dispatchers.IO) {
                GratiaApp.instance.providerManager.youtubeMusicProvider.getPlaylist(playlistId)
            }
            if (res != null) {
                playlist = res
            } else {
                error = "Couldn't load playlist details."
            }
        } catch (e: Exception) {
            error = "Failed to load playlist: ${e.message}"
        } finally {
            isLoading = false
        }
    }

    selectedSongForMenu?.let { song ->
        val librarySongIds by playerViewModel.librarySongIds.collectAsState()
        val snackbarHostState = com.gratia.music.ui.LocalSnackbarHostState.current
        val scope = rememberCoroutineScope()
        val showAdd = song.id !in librarySongIds && !song.isDownloaded && !song.isFavorite
        SongMenuSheet(
            song = song,
            isFavorite = favoriteSongIds.contains(song.id),
            onDismiss = { selectedSongForMenu = null },
            onPlayNext = { playerViewModel.playNext(song) },
            onAddToQueue = { playerViewModel.addToQueue(song) },
            onToggleLike = { playerViewModel.toggleFavorite(song) },
            onAddToPlaylist = {
                selectedSongForMenu = null
                showAddToPlaylistFor = song
            },
            downloadState = playerViewModel.downloadStateFor(song),
            onDownload = { playerViewModel.downloadSong(song) },
            onRemoveDownload = { playerViewModel.removeDownload(song) },
            onAddToLibrary = if (showAdd) {
                {
                    playerViewModel.addToLibrary(song)
                    scope.launch { snackbarHostState.showSnackbar("Added '${song.title}' to Library") }
                }
            } else null,
            onGoToArtist = song.providerArtistId?.takeIf { it.isNotBlank() }?.let { id ->
                { selectedSongForMenu = null; onNavigateToArtist(id) }
            },
            onGoToAlbum = song.providerAlbumId?.takeIf { it.isNotBlank() }?.let { id ->
                { selectedSongForMenu = null; onNavigateToAlbum(id) }
            }
        )
    }

    showAddToPlaylistFor?.let { song ->
        AddToPlaylistSheet(
            song = song,
            onDismiss = { showAddToPlaylistFor = null }
        )
    }

    val currentPlaylist = playlist
    val trackEntities = remember(currentPlaylist) {
        val playlistArt = currentPlaylist?.artworkUrl
        currentPlaylist?.tracks?.map { track ->
            val entity = RemoteTrackMapper.toSongEntity(track)
            entity.copy(
                artworkUrl = entity.artworkUrl ?: playlistArt,
                coverArtPath = entity.coverArtPath ?: playlistArt
            )
        } ?: emptyList()
    }
    val bottomInset = LocalBottomPadding.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
    ) {
        CollectionDetailHeader(onBack = onBack)

        when {
            isLoading -> {
                DetailPageSkeleton(knownTitle = knownTitle)
            }

            error != null || currentPlaylist == null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        GratiaText(
                            text = error ?: "Playlist not found",
                            style = GratiaTheme.typography.body,
                            color = GratiaTheme.colors.textSecondary
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onBack,
                            colors = ButtonDefaults.buttonColors(containerColor = GratiaTheme.colors.accent)
                        ) {
                            Text("Go Back", color = Color.White)
                        }
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = GratiaTheme.spacing.small,
                        bottom = bottomInset + GratiaTheme.spacing.heroLarge
                    )
                ) {
                    item(key = "hero") {
                        CollectionDetailHero(
                            artwork = currentPlaylist.artworkUrl,
                            title = currentPlaylist.title,
                            subtitle = currentPlaylist.author?.takeIf { it.isNotBlank() },
                            meta = trackCountText(currentPlaylist),
                        )
                    }

                    if (trackEntities.isNotEmpty()) {
                        item(key = "actions") {
                            Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))
                            CollectionDetailActions(
                                onPlay = {
                                    playerViewModel.playSong(
                                        trackEntities.first(),
                                        trackEntities,
                                        PlaybackOrigin.PLAYLIST,
                                    )
                                },
                                onShuffle = {
                                    val shuffled = trackEntities.shuffled()
                                    playerViewModel.playSong(
                                        shuffled.first(),
                                        shuffled,
                                        PlaybackOrigin.PLAYLIST,
                                    )
                                },
                            )
                            Spacer(Modifier.height(GratiaTheme.spacing.mediumSmall))
                        }
                    }

                    // Where a description exists it sits between the actions
                    // and the tracks, on the page's own ground.
                    if (!currentPlaylist.description.isNullOrBlank()) {
                        item(key = "about") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = GratiaTheme.spacing.mediumLarge,
                                        end = GratiaTheme.spacing.mediumLarge,
                                        top = GratiaTheme.spacing.mediumSmall,
                                        bottom = GratiaTheme.spacing.small
                                    )
                            ) {
                                Text(
                                    text = "About this playlist",
                                    fontFamily = SpaceGrotesk,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp,
                                    color = GratiaTheme.colors.textPrimary,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = currentPlaylist.description,
                                    fontFamily = Inter,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    color = GratiaTheme.colors.textSecondary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    itemsIndexed(trackEntities, key = { _, s -> s.id }) { index, song ->
                        CollectionTrackRow(
                            song = song,
                            index = index,
                            isActive = currentSong?.id == song.id,
                            isPlaying = currentSong?.id == song.id && isPlaying,
                            onClick = {
                                playerViewModel.playSong(
                                    song,
                                    trackEntities,
                                    PlaybackOrigin.PLAYLIST,
                                )
                            },
                            onMoreClick = { selectedSongForMenu = song },
                            modifier = Modifier.padding(horizontal = GratiaTheme.spacing.small)
                        )
                    }
                }
            }
        }
    }
}

/** "42 tracks" from whichever count the page actually knows. */
private fun trackCountText(playlist: RemotePlaylist): String? {
    val count = playlist.trackCount ?: playlist.tracks.size.takeIf { it > 0 }
    return count?.let { "$it track${if (it == 1) "" else "s"}" }
}
