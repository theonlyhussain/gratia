package com.gratia.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.SavedAlbumRepository
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.provider.RemoteAlbum
import com.gratia.music.provider.RemoteTrackMapper
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.components.AddToPlaylistSheet
import com.gratia.music.ui.components.CollectionDetailActions
import com.gratia.music.ui.components.CollectionDetailHeader
import com.gratia.music.ui.components.CollectionHeaderButton
import com.gratia.music.ui.components.CollectionDetailHero
import com.gratia.music.ui.components.CollectionTrackRow
import com.gratia.music.ui.components.DetailPageSkeleton
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.SongMenuSheet
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A remote album, drawn as the same collection page as the offline album.
 *
 * The page is the local album screen's layout: back control, centered square
 * sleeve, title, artist, Play (and Shuffle), then the track list. Only the
 * track rows differ — a remote track is streamed from the catalogue, so it has
 * no per-row artwork here ([CollectionTrackRow] decides that from the track's
 * origin). The sleeve itself is the album's own cover and is never replaced by
 * a track's thumbnail.
 */
@Composable
fun RemoteAlbumScreen(
    browseId: String,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit,
    onNavigateToArtist: (String) -> Unit = {},
    /** Display title known from the point of navigation, shown before the fetch answers. */
    knownTitle: String? = null,
) {
    var album by remember { mutableStateOf<RemoteAlbum?>(null) }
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

    LaunchedEffect(browseId, isOnline, onlineDataEnabled) {
        if (com.gratia.music.data.local.LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)) {
            if (album == null) {
                error = if (!onlineDataEnabled) "Online data is disabled." else "You're offline. Connect to view this album."
            }
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        error = null
        try {
            val res = withContext(Dispatchers.IO) {
                GratiaApp.instance.providerManager.youtubeMusicProvider.getAlbum(browseId)
            }
            if (res != null) {
                // Same merge rule as the artist page: a partial album response
                // keeps the fields it did not supply rather than blanking them.
                album = com.gratia.music.provider.RemoteDetailMerge.mergeAlbum(album, res)
            } else {
                error = "Couldn't load album details."
            }
        } catch (e: Exception) {
            error = "Failed to load album: ${e.message}"
        } finally {
            isLoading = false
        }
    }

    // Saved state, read from the same table the Library's Albums list reads.
    val savedAlbumRepo = remember {
        SavedAlbumRepository(GratiaApp.instance.database.savedAlbumDao())
    }
    val isAlbumSaved by remember(browseId) { savedAlbumRepo.isSavedFlow(browseId) }
        .collectAsState(initial = false)
    val saveScope = rememberCoroutineScope()

    selectedSongForMenu?.let { song ->
        val librarySongIds by playerViewModel.librarySongIds.collectAsState()
        val snackbarHostState = com.gratia.music.ui.LocalSnackbarHostState.current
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
                    saveScope.launch { snackbarHostState.showSnackbar("Added '${song.title}' to Library") }
                }
            } else null,
            // Useful from an album page; "Go to album" would be circular.
            onGoToArtist = song.providerArtistId?.takeIf { it.isNotBlank() }?.let { id ->
                { selectedSongForMenu = null; onNavigateToArtist(id) }
            }
        )
    }

    showAddToPlaylistFor?.let { song ->
        AddToPlaylistSheet(
            song = song,
            onDismiss = { showAddToPlaylistFor = null }
        )
    }

    val currentAlbum = album
    val trackEntities = remember(currentAlbum) {
        val albumArt = currentAlbum?.artworkUrl
        val albumTitle = currentAlbum?.title
        val albumId = currentAlbum?.id
        currentAlbum?.tracks?.map { track ->
            val entity = RemoteTrackMapper.toSongEntity(track)
            entity.copy(
                album = entity.album ?: albumTitle,
                providerAlbumId = entity.providerAlbumId ?: albumId,
                artworkUrl = entity.artworkUrl ?: albumArt,
                coverArtPath = entity.coverArtPath ?: albumArt
            )
        } ?: emptyList()
    }
    val bottomInset = LocalBottomPadding.current
    val artistName = currentAlbum?.artists?.joinToString(", ") { it.name }
        ?.takeIf { it.isNotBlank() }
    val artistId = currentAlbum?.artists?.firstOrNull()?.id

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
    ) {
        CollectionDetailHeader(onBack = onBack) {
            CollectionHeaderButton(
                icon = if (isAlbumSaved) Icons.Default.Check else Icons.Default.Add,
                contentDescription = if (isAlbumSaved) "Saved" else "Save album",
                onClick = {
                    val loaded = currentAlbum ?: return@CollectionHeaderButton
                    saveScope.launch {
                        if (isAlbumSaved) {
                            savedAlbumRepo.unsave(browseId)
                        } else {
                            savedAlbumRepo.save(
                                remoteId = browseId,
                                title = loaded.title,
                                artistName = loaded.artists.firstOrNull()?.name,
                                artistId = artistId,
                                artworkUrl = loaded.artworkUrl,
                                year = loaded.year,
                            )
                        }
                    }
                }
            )
        }

        when {
            isLoading -> {
                // Skeleton, not a spinner: the title the listener tapped is
                // already known, and the skeleton's geometry matches the real
                // page so nothing jumps when the data lands.
                DetailPageSkeleton(knownTitle = knownTitle)
            }

            error != null || currentAlbum == null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        GratiaText(
                            text = error ?: "Album not found",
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
                            artwork = currentAlbum.artworkUrl,
                            title = currentAlbum.title,
                            subtitle = artistName,
                            meta = albumInfoLine(currentAlbum),
                            onSubtitleClick = artistId
                                ?.takeIf { it.isNotBlank() }
                                ?.let { id -> { onNavigateToArtist(id) } },
                        )
                    }

                    item(key = "actions") {
                        Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))
                        CollectionDetailActions(
                            onPlay = {
                                trackEntities.firstOrNull()?.let {
                                    playerViewModel.playSong(it, trackEntities, PlaybackOrigin.ALBUM)
                                }
                            },
                            onShuffle = if (trackEntities.isNotEmpty()) {
                                {
                                    val shuffled = trackEntities.shuffled()
                                    playerViewModel.playSong(
                                        shuffled.first(),
                                        shuffled,
                                        PlaybackOrigin.ALBUM,
                                    )
                                }
                            } else null,
                        )
                        Spacer(Modifier.height(GratiaTheme.spacing.mediumSmall))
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
                                    PlaybackOrigin.ALBUM,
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

/** "2024 • 12 tracks • 44 min" from whichever fields the album actually carries. */
private fun albumInfoLine(album: RemoteAlbum): String? =
    listOfNotNull(
        album.year,
        album.trackCount?.let { "$it track${if (it == 1) "" else "s"}" },
        album.durationText,
    ).joinToString(" • ").takeIf { it.isNotBlank() }
