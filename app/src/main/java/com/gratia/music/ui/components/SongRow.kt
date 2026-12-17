package com.gratia.music.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.hasRemoteIdentity
import com.gratia.music.download.DownloadState
import com.gratia.music.download.downloadKey
import com.gratia.music.ui.LocalNavController
import com.gratia.music.ui.LocalPlayerViewModel
import com.gratia.music.ui.components.SongMenuSheet
import com.gratia.music.ui.components.SongInfoDialog
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.player.formatTime
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Library song row. Translates SongRow.tsx from the web prototype.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: SongEntity,
    index: Int,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    badge: String? = null,
    /**
     * Whether this row draws the track's own artwork. Collection lists decide
     * this from the track's origin (see [CollectionTrackRow]); a remote track
     * row is text-only and must not reserve the thumbnail's space.
     */
    showArtwork: Boolean = true,
    modifier: Modifier = Modifier
) {
    val playerViewModel = LocalPlayerViewModel.current
    var showDownloadStatus by remember { mutableStateOf(false) }

    val firstMood = song.mood?.split(",")?.firstOrNull()?.trim()
    var showMenu by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showMultipleArtistSelector by remember { mutableStateOf(false) }
    var multipleArtistsList by remember { mutableStateOf<List<String>>(emptyList()) }

    val navController = com.gratia.music.ui.LocalNavController.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val snackbarHostState = com.gratia.music.ui.LocalSnackbarHostState.current
    val scope = rememberCoroutineScope()

    val haptics = GratiaTheme.haptics
    val view = androidx.compose.ui.platform.LocalView.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (isActive) Modifier.background(GratiaTheme.colors.glassBorder)
                else Modifier
            )
            .combinedClickable(
                interactionSource = null,
                indication = BounceIndication,
                onClick = {
                    haptics.light(view)
                    onClick()
                },
                onLongClick = { 
                    haptics.heavy(view)
                    onLongClick?.invoke() ?: run { showMenu = true } 
                }
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Track number or active playing indicator (loading state scoped inside slot).
        SongRowTrackIndicatorSlot(
            songId = song.id,
            index = index,
            isActive = isActive,
            isPlaying = isPlaying,
            playerViewModel = playerViewModel,
        )

        Spacer(Modifier.width(if (showArtwork) 12.dp else 16.dp))

        // Cover art image. Remote collection rows pass showArtwork = false: no
        // image is requested and no empty container is left behind.
        if (showArtwork) {
            Box {
                CoverArtImage(
                    coverArtPath = song.coverArtPath,
                    fallbackUrl = song.artworkUrl,
                    coverSource = song.coverSource,
                    title = song.title,
                    artist = song.artist,
                    size = 48.dp,
                    cornerRadius = 4.dp,
                    fontSize = 12.sp
                )
            }

            Spacer(Modifier.width(12.dp))
        }

        // Title + Artist
        Column(modifier = Modifier.weight(1f)) {
            Text(
                song.title,
                style = GratiaTheme.typography.body,
                fontWeight = FontWeight.Medium,
                color = if (isActive) GratiaTheme.colors.accent else GratiaTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row {
                Text(
                    song.artist,
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.textSecondary,
                    maxLines = 1,
                    modifier = Modifier.clickable {
                        when (val outcome = com.gratia.music.ui.player.ArtistClickResolver.resolveInitialClick(song)) {
                            is com.gratia.music.ui.player.ArtistClickResolver.Outcome.OpenRemoteArtist -> {
                                navController.navigate(
                                    "remote_artist/${android.net.Uri.encode(outcome.channelId)}"
                                )
                            }
                            is com.gratia.music.ui.player.ArtistClickResolver.Outcome.OpenLocalArtist -> {
                                navController.navigate("artist?name=${android.net.Uri.encode(outcome.artistName)}")
                            }
                            is com.gratia.music.ui.player.ArtistClickResolver.Outcome.ResolveRemoteByName -> {
                                navController.navigate("artist?name=${android.net.Uri.encode(outcome.artistName)}")
                            }
                            is com.gratia.music.ui.player.ArtistClickResolver.Outcome.ShowMultiArtistPicker -> {
                                multipleArtistsList = outcome.artists
                                showMultipleArtistSelector = true
                            }
                            com.gratia.music.ui.player.ArtistClickResolver.Outcome.NoOp -> Unit
                        }
                    }
                )
            }
            // Badge (e.g., "Lyrics match")
            if (badge != null) {
                Text(
                    badge,
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.accent,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Mood pill
        if (firstMood != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = androidx.compose.ui.graphics.Color.Transparent,
                border = ButtonDefaults.outlinedButtonBorder.copy(
                    brush = androidx.compose.ui.graphics.SolidColor(GratiaTheme.colors.surfaceHover)
                )
            ) {
                Text(
                    firstMood,
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
        }

        if (song.hasRemoteIdentity()) {
            SongRowDownloadBadgeSlot(
                song = song,
                playerViewModel = playerViewModel,
                onInspectProgress = { showDownloadStatus = true },
            )
        }

        // Duration. A remote row that never stated one is *unknown*, not zero:
        // printing 0:00 claimed every such track was empty. Nothing is drawn
        // until a real length is known.
        if (song.durationMs > 0) {
            Spacer(Modifier.width(6.dp))
            Text(
                formatTime(song.durationMs),
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary
            )
        }
        
        if (onMoreClick != null) {
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = { showMenu = true },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = "More options",
                    tint = GratiaTheme.colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    if (showMenu) {
        val isFavorite by remember(song.id) {
            playerViewModel.favoriteSongIds
                .map { it.contains(song.id) }
                .distinctUntilChanged()
        }.collectAsState(initial = song.id in playerViewModel.favoriteSongIds.value)
        // Source-aware targets: a remote track has catalogue ids to route on, a
        // local file does not — and an action that cannot be honoured is passed
        // as null so its tile is not drawn.
        val remoteAlbumId = song.providerAlbumId?.takeIf { song.hasRemoteIdentity() && it.isNotBlank() }
        val remoteArtistId = song.providerArtistId?.takeIf { song.hasRemoteIdentity() && it.isNotBlank() }
        val librarySongIds by playerViewModel.librarySongIds.collectAsState()
        val liveDownloadState by remember(song.id, song.providerTrackId, song.isDownloaded, song.storageProvider) {
            if (song.hasRemoteIdentity()) {
                playerViewModel.downloadStates
                    .map { effectiveDownloadState(song, it, SongEntity::downloadKey) }
                    .distinctUntilChanged()
            } else {
                flowOf(DownloadState.NotDownloaded)
            }
        }.collectAsState(
            initial = if (song.isDownloaded) DownloadState.Downloaded else DownloadState.NotDownloaded
        )
        val menuPolicy = remember(song, librarySongIds) {
            com.gratia.music.data.model.SongActionRules.menuPolicy(song, librarySongIds)
        }
        SongMenuSheet(
            song = song,
            isFavorite = isFavorite,
            onDismiss = { showMenu = false },
            onPlayNext = { playerViewModel.playNext(song) },
            onAddToQueue = { playerViewModel.addToQueue(song) },
            onAddToPlaylist = { 
                showMenu = false
                showAddToPlaylist = true 
            },
            // The download tile must actually download — a row's menu offering
            // a "Download" button that does nothing is worse than not offering
            // it. State comes from the app-wide ledger, so a row reflects a
            // download started anywhere else.
            downloadState = liveDownloadState,
            onDownload = { playerViewModel.downloadSong(song) },
            onCancelDownload = { playerViewModel.cancelDownload(song) },
            onRemoveDownload = { playerViewModel.removeDownload(song) },
            onToggleLike = { playerViewModel.toggleFavorite(song) },
            // Source-aware routing: a remote track opens the remote page keyed
            // by its provider id; a local file's album/artist is metadata, not
            // a catalogue route.
            onGoToAlbum = remoteAlbumId?.let { id ->
                {
                    // The row knows the album's display name; carrying it in
                    // the route lets the destination page show the title
                    // immediately while its details load.
                    val title = android.net.Uri.encode(song.album ?: song.title)
                    navController.navigate("remote_album/${android.net.Uri.encode(id)}?title=$title")
                }
            },
            onGoToArtist = when {
                remoteArtistId != null && com.gratia.music.utils.ArtistParser.parseArtists(song).size <= 1 -> {
                    { navController.navigate("remote_artist/${android.net.Uri.encode(remoteArtistId)}") }
                }
                song.hasRemoteIdentity() -> {
                    {
                        val parsed = com.gratia.music.utils.ArtistParser.parseArtists(song)
                        if (parsed.size > 1) {
                            showMenu = false
                            multipleArtistsList = parsed
                            showMultipleArtistSelector = true
                        } else if (remoteArtistId != null) {
                            navController.navigate("remote_artist/${android.net.Uri.encode(remoteArtistId)}")
                        }
                    }
                }
                else -> null
            },
            // There is no standalone lyrics-editor destination for a list row;
            // the editor lives in the player. Offering a tile that navigates to
            // an unregistered route crashes, so it is simply not offered here.
            onEditLyrics = null,
            onSongInfo = { showInfo = true },
            onAddToLibrary = if (menuPolicy.showAddToLibrary) {
                {
                    playerViewModel.addToLibrary(song)
                    scope.launch { snackbarHostState.showSnackbar("Added '${song.title}' to Library") }
                }
            } else null,
            deleteLabel = menuPolicy.libraryRemovalLabel ?: "Remove from Library",
            onDelete = if (menuPolicy.showLibraryRemoval) {
                {
                    showMenu = false
                    showDeleteConfirm = true
                }
            } else null,
        )
    }

    if (showInfo) {
        SongInfoDialog(
            song = song,
            onDismiss = { showInfo = false }
        )
    }

    if (showAddToPlaylist) {
        com.gratia.music.ui.components.AddToPlaylistSheet(
            song = song,
            onDismiss = { showAddToPlaylist = false }
        )
    }

    if (showDeleteConfirm) {
        val librarySongIds by playerViewModel.librarySongIds.collectAsState()
        val liveDownloadState by remember(song.id, song.providerTrackId, song.isDownloaded, song.storageProvider) {
            if (song.hasRemoteIdentity()) {
                playerViewModel.downloadStates
                    .map { effectiveDownloadState(song, it, SongEntity::downloadKey) }
                    .distinctUntilChanged()
            } else {
                flowOf(DownloadState.NotDownloaded)
            }
        }.collectAsState(
            initial = if (song.isDownloaded) DownloadState.Downloaded else DownloadState.NotDownloaded
        )
        val menuPolicy = remember(song, librarySongIds) {
            com.gratia.music.data.model.SongActionRules.menuPolicy(song, librarySongIds)
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { 
                androidx.compose.material3.Text(
                    text = menuPolicy.removalConfirmTitle.ifBlank { "Remove from Library" }, 
                    fontFamily = com.gratia.music.ui.theme.SpaceGrotesk, 
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, 
                    color = GratiaTheme.colors.textPrimary
                ) 
            },
            text = { 
                androidx.compose.material3.Text(
                    text = menuPolicy.removalConfirmBody.ifBlank { "Remove '${song.title}' from your library?" }, 
                    fontFamily = com.gratia.music.ui.theme.Inter, 
                    color = GratiaTheme.colors.textSecondary
                ) 
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        val removedMsg = menuPolicy.removalDoneMessage.ifBlank { "Removed from Library" }
                        playerViewModel.deleteSong(song)
                        scope.launch {
                            val result = snackbarHostState.showSnackbar(
                                message = removedMsg,
                                actionLabel = "Undo",
                                duration = androidx.compose.material3.SnackbarDuration.Short
                            )
                            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                playerViewModel.restoreSong(song)
                            }
                        }
                    },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = GratiaTheme.colors.error)
                ) {
                    androidx.compose.material3.Text("Remove", fontFamily = com.gratia.music.ui.theme.Inter, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showDeleteConfirm = false },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = GratiaTheme.colors.textSecondary)
                ) {
                    androidx.compose.material3.Text("Cancel", fontFamily = com.gratia.music.ui.theme.Inter)
                }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface)
        )
    }

    if (showMultipleArtistSelector) {
        MultipleArtistSelectorSheet(
            artists = multipleArtistsList,
            onArtistClick = { artistName ->
                showMultipleArtistSelector = false
                when (val resolved = com.gratia.music.ui.player.ArtistClickResolver.resolveFromPicker(song, artistName)) {
                    is com.gratia.music.ui.player.ArtistClickResolver.Outcome.OpenRemoteArtist -> {
                        navController.navigate("remote_artist/${android.net.Uri.encode(resolved.channelId)}")
                    }
                    is com.gratia.music.ui.player.ArtistClickResolver.Outcome.OpenLocalArtist -> {
                        navController.navigate("artist?name=${android.net.Uri.encode(resolved.artistName)}")
                    }
                    is com.gratia.music.ui.player.ArtistClickResolver.Outcome.ResolveRemoteByName -> {
                        navController.navigate("artist?name=${android.net.Uri.encode(resolved.artistName)}")
                    }
                    com.gratia.music.ui.player.ArtistClickResolver.Outcome.NoOp -> Unit
                    else -> navController.navigate("artist?name=${android.net.Uri.encode(artistName)}")
                }
            },
            onDismissRequest = { showMultipleArtistSelector = false }
        )
    }

    if (showDownloadStatus) {
        val liveDownloadState by remember(song.id, song.providerTrackId, song.isDownloaded, song.storageProvider) {
            if (song.hasRemoteIdentity()) {
                playerViewModel.downloadStates
                    .map { effectiveDownloadState(song, it, SongEntity::downloadKey) }
                    .distinctUntilChanged()
            } else {
                flowOf(DownloadState.NotDownloaded)
            }
        }.collectAsState(
            initial = if (song.isDownloaded) DownloadState.Downloaded else DownloadState.NotDownloaded
        )
        DownloadStatusSheet(
            song = song,
            downloadState = liveDownloadState,
            onCancelDownload = { playerViewModel.cancelDownload(song) },
            onRetryDownload = { playerViewModel.downloadSong(song) },
            onDismiss = { showDownloadStatus = false },
        )
    }
}

@Composable
private fun SongRowTrackIndicatorSlot(
    songId: String,
    index: Int,
    isActive: Boolean,
    isPlaying: Boolean,
    playerViewModel: com.gratia.music.player.PlayerViewModel,
) {
    val isLoading by remember(songId, playerViewModel) {
        playerViewModel.loadingSongId
            .map { it == songId }
            .distinctUntilChanged()
    }.collectAsState(initial = playerViewModel.loadingSongId.value == songId)
    SongTrackIndexOrIndicator(
        index = index,
        isActive = isActive,
        isPlaying = isPlaying,
        isLoading = isLoading,
    )
}

@Composable
private fun SongRowDownloadBadgeSlot(
    song: SongEntity,
    playerViewModel: com.gratia.music.player.PlayerViewModel,
    onInspectProgress: () -> Unit,
) {
    val liveDownloadState by remember(song.id, song.providerTrackId, song.isDownloaded, song.storageProvider, playerViewModel) {
        playerViewModel.downloadStates
            .map { effectiveDownloadState(song, it, SongEntity::downloadKey) }
            .distinctUntilChanged()
    }.collectAsState(
        initial = if (song.isDownloaded) DownloadState.Downloaded else DownloadState.NotDownloaded
    )
    if (liveDownloadState is DownloadState.Resolving ||
        liveDownloadState is DownloadState.Downloading ||
        liveDownloadState is DownloadState.Failed
    ) {
        Spacer(Modifier.width(6.dp))
        SongDownloadIndicator(
            songTitle = song.title,
            downloadState = liveDownloadState,
            onDownload = { playerViewModel.downloadSong(song) },
            onInspectProgress = onInspectProgress,
        )
    }
}

@Composable
internal fun SongTrackIndexOrIndicator(
    index: Int,
    isActive: Boolean,
    isPlaying: Boolean,
    isLoading: Boolean = false,
) {
    val rowIsPlaying = isActive && isPlaying
    Box(modifier = Modifier.width(24.dp), contentAlignment = Alignment.Center) {
        when {
            isLoading -> {
                androidx.compose.material3.CircularProgressIndicator(
                    modifier = Modifier
                        .size(16.dp)
                        .semantics {
                            contentDescription = "Loading"
                        },
                    strokeWidth = 2.dp,
                    color = GratiaTheme.colors.accent,
                    trackColor = GratiaTheme.colors.surfaceHover,
                )
            }
            isActive -> {
                PlayingIndicator(isPaused = !rowIsPlaying)
            }
            else -> {
                Text(
                    "${index + 1}",
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.textSecondary,
                )
            }
        }
    }
}


