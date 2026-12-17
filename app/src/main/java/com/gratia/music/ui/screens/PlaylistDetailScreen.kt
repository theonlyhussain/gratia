package com.gratia.music.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.PlaylistEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.ui.components.CollectionArtworkCorner
import com.gratia.music.ui.components.CollectionDetailActions
import com.gratia.music.ui.components.CollectionDetailHeader
import com.gratia.music.ui.components.CollectionDetailHero
import com.gratia.music.ui.components.CollageArtwork
import com.gratia.music.ui.components.EmptyStateView
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.GratiaIcon
import com.gratia.music.ui.components.GratiaIconButton
import com.gratia.music.ui.components.GratiaButton
import com.gratia.music.ui.selection.SelectableSongRow
import com.gratia.music.ui.selection.SelectionManager
import com.gratia.music.ui.selection.SelectionToolbar
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.data.CoverColorCache
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material.icons.filled.CameraAlt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: String,
    autoOpenAddMusic: Boolean = false,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit
) {
    val playlistDao = remember { GratiaApp.instance.database.playlistDao() }
    val playlistFlow by playlistDao.getPlaylist(playlistId).collectAsState(initial = null)
    val playlistSongs by playlistDao.getSongsForPlaylist(playlistId).collectAsState(initial = emptyList())
    
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current

    val selectionManager = remember { SelectionManager() }
    val selectedIds by selectionManager.selectedIds.collectAsState()
    val isSelectionMode by selectionManager.isSelectionMode.collectAsState()

    var showMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // Arriving from the create flow (playlist spec 16), Add Music is already
    // open — the question "what now?" is answered by the screen itself.
    var showAddMusic by remember { mutableStateOf(autoOpenAddMusic) }

    val playlist = playlistFlow ?: return

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val savedPath = com.gratia.music.ui.components.PlaylistCoverStorage
                .persistCustomCover(context, playlist.id, uri)
            if (savedPath != null) {
                playlistDao.insertPlaylist(
                    playlist.copy(
                        coverArtUri = savedPath,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "Cover updated", android.widget.Toast.LENGTH_SHORT).show()
                }
            } else {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "Failed to update cover", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Colors for animated background
    var color1 by remember { mutableStateOf(CoverColorCache.FALLBACK.darkMuted) }
    var color2 by remember { mutableStateOf(CoverColorCache.FALLBACK.dominant) }

    LaunchedEffect(playlist.coverArtUri, playlistSongs) {
        val resolvedArt = com.gratia.music.ui.components.PlaylistArtworkResolver.resolve(
            customCoverUri = playlist.coverArtUri,
            songs = playlistSongs,
        )
        when (resolvedArt) {
            is com.gratia.music.ui.components.PlaylistArtworkSource.CustomCover -> {
                val colors = CoverColorCache.getColors(playlist.id, resolvedArt.source)
                color1 = colors.darkMuted
                color2 = colors.dominant
            }
            is com.gratia.music.ui.components.PlaylistArtworkSource.Collage -> {
                val colors1 = CoverColorCache.getColors(playlistSongs.firstOrNull()?.id ?: playlist.id, resolvedArt.songArtworks[0])
                color1 = colors1.darkMuted
                if (resolvedArt.songArtworks.size > 1) {
                    val colors2 = CoverColorCache.getColors(playlistSongs.getOrNull(1)?.id ?: playlist.id, resolvedArt.songArtworks[1])
                    color2 = colors2.darkMuted
                } else {
                    color2 = colors1.dominant
                }
            }
            is com.gratia.music.ui.components.PlaylistArtworkSource.Placeholder -> Unit
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "PlaylistBg")
    val animatedColor1 by infiniteTransition.animateColor(
        initialValue = color1,
        targetValue = color2,
        animationSpec = infiniteRepeatable(
            animation = tween(10000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "BgColor1"
    )
    val animatedColor2 by infiniteTransition.animateColor(
        initialValue = color2,
        targetValue = color1,
        animationSpec = infiniteRepeatable(
            animation = tween(10000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "BgColor2"
    )

    val bgColor = GratiaTheme.colors.background

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            animatedColor1.copy(alpha = 0.5f),
                            bgColor,
                            bgColor
                        )
                    )
                )
            }
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            // The shared inset already carries the navigation bar and the mini
            // player (insets spec 25) — the last row stays reachable above both,
            // at every screen height and with either navigation mode.
            contentPadding = PaddingValues(
                bottom = com.gratia.music.ui.LocalBottomPadding.current + GratiaTheme.spacing.heroLarge
            )
        ) {
            item {
                // The same collection header every album uses: centered square
                // artwork, title, then the song-count/duration line. A custom
                // playlist cover wins over the collage, exactly as before.
                val totalDurationMs = playlistSongs.sumOf { it.durationMs.coerceAtLeast(0L) }
                val minutes = totalDurationMs / (1000 * 60)
                val countLabel = if (playlistSongs.size == 1) "1 song" else "${playlistSongs.size} songs"
                val metaText = if (minutes > 0) "$countLabel • $minutes min" else countLabel
                CollectionDetailHero(
                    artwork = playlist.coverArtUri,
                    title = playlist.name,
                    meta = metaText,
                    modifier = Modifier.padding(
                        top = 64.dp,
                        bottom = GratiaTheme.spacing.large
                    ),
                    artworkOverride = {
                        Box(
                            modifier = Modifier
                                .shadow(32.dp, GratiaTheme.shapes.extraLarge, spotColor = GratiaTheme.colors.accent),
                            contentAlignment = Alignment.Center
                        ) {
                            com.gratia.music.ui.components.PlaylistArtwork(
                                playlist = playlist,
                                songs = playlistSongs,
                                size = 240.dp,
                                cornerRadius = CollectionArtworkCorner,
                                sizePx = com.gratia.music.ui.components.LARGE_ARTWORK_PX,
                            )
                        }
                    }
                )

                Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))

                CollectionDetailActions(
                    onPlay = {
                        if (playlistSongs.isNotEmpty()) {
                            playerViewModel.playSong(playlistSongs.first(), playlistSongs, PlaybackOrigin.PLAYLIST, contextTitle = playlist.name)
                        }
                    },
                    onShuffle = if (playlistSongs.isNotEmpty()) {
                        {
                            playerViewModel.toggleShuffle()
                            playerViewModel.playSong(playlistSongs.random(), playlistSongs, PlaybackOrigin.PLAYLIST, contextTitle = playlist.name)
                        }
                    } else null
                )

                Spacer(Modifier.height(GratiaTheme.spacing.mediumSmall))
            }

            if (playlistSongs.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = Icons.Default.QueueMusic,
                        headline = "Empty Playlist",
                        description = "Add some songs to this playlist to start listening.",
                        actionLabel = "Add Music",
                        onActionClick = { showAddMusic = true }
                    )
                }
            } else {
                itemsIndexed(playlistSongs, key = { _, s -> s.id }) { index, song ->
                    SelectableSongRow(
                        song = song,
                        index = index,
                        isActive = currentSong?.id == song.id,
                        isPlaying = currentSong?.id == song.id && isPlaying,
                        isSelectionMode = isSelectionMode,
                        isSelected = selectedIds.contains(song.id),
                        onPlay = { playerViewModel.playSong(song, playlistSongs, PlaybackOrigin.PLAYLIST, contextTitle = playlist.name) },
                        onLongPress = { selectionManager.startSelection(song.id) },
                        onToggleSelection = { selectionManager.toggle(song.id) },
                        modifier = Modifier.padding(horizontal = GratiaTheme.spacing.small)
                    )
                }
            }
        }

        // Top Bar Overlay — the same single back control as every collection.
        CollectionDetailHeader(onBack = onBack) {
            Box {
                GratiaIconButton(
                    icon = Icons.Default.MoreVert,
                    contentDescription = "Options",
                    onClick = { showMenu = true },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(GratiaTheme.colors.surface),
                    tint = GratiaTheme.colors.textSecondary
                )
                
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    modifier = Modifier.background(com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface))
                ) {
                    DropdownMenuItem(
                        text = { GratiaText("Add Music", style = GratiaTheme.typography.body, color = GratiaTheme.colors.textPrimary) },
                        onClick = { showMenu = false; showAddMusic = true }
                    )
                    DropdownMenuItem(
                        text = { GratiaText("Edit Picture", style = GratiaTheme.typography.body, color = GratiaTheme.colors.textPrimary) },
                        onClick = { showMenu = false; coverPicker.launch(arrayOf("image/*")) }
                    )
                    DropdownMenuItem(
                        text = { GratiaText("Rename Playlist", style = GratiaTheme.typography.body, color = GratiaTheme.colors.textPrimary) },
                        onClick = { showMenu = false; showRenameDialog = true }
                    )
                    DropdownMenuItem(
                        text = { GratiaText("Delete Playlist", style = GratiaTheme.typography.body, color = GratiaTheme.colors.error) },
                        onClick = { showMenu = false; showDeleteConfirm = true }
                    )
                }
            }
        }
        
        // Selection Toolbar
        AnimatedVisibility(
            visible = isSelectionMode,
            enter = slideInVertically(
                initialOffsetY = { -it },
                animationSpec = spring(
                    dampingRatio = 0.8f,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) + fadeIn(),
            exit = slideOutVertically(
                targetOffsetY = { -it }
            ) + fadeOut()
        ) {
            SelectionToolbar(
                selectedCount = selectedIds.size,
                totalCount = playlistSongs.size,
                onAddToQueue = {
                    val selectedSongs = playlistSongs.filter { selectedIds.contains(it.id) }
                    selectedSongs.forEach { playerViewModel.addToQueue(it) }
                    android.widget.Toast.makeText(context, "${selectedSongs.size} songs added to queue", android.widget.Toast.LENGTH_SHORT).show()
                    selectionManager.clearSelection()
                },
                onAddToPlaylist = {
                    selectionManager.clearSelection()
                },
                onDelete = {
                    val selectedSongs = playlistSongs.filter { selectedIds.contains(it.id) }
                    scope.launch {
                        selectedSongs.forEach { song ->
                            playlistDao.removeSongFromPlaylist(com.gratia.music.data.model.PlaylistSongCrossRef(playlistId, song.id))
                        }
                        withContext(Dispatchers.Main) {
                            android.widget.Toast.makeText(context, "${selectedSongs.size} songs removed from playlist", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    selectionManager.clearSelection()
                },
                onSelectAll = {
                    if (selectedIds.size == playlistSongs.size) {
                        selectionManager.clearSelection()
                    } else {
                        selectionManager.selectAll(playlistSongs.map { it.id })
                    }
                },
                onClose = { selectionManager.clearSelection() }
            )
        }
    }

    if (showAddMusic) {
        com.gratia.music.ui.components.AddMusicSheet(
            playlistId = playlist.id,
            playlistName = playlist.name,
            onDismiss = { showAddMusic = false }
        )
    }

    if (showRenameDialog) {
        var newName by remember { mutableStateOf(playlist.name) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = {
                GratiaText(
                    text = "Rename Playlist",
                    style = GratiaTheme.typography.title,
                    color = GratiaTheme.colors.textPrimary
                )
            },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    textStyle = GratiaTheme.typography.body.copy(color = GratiaTheme.colors.textPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = GratiaTheme.colors.accent,
                        unfocusedBorderColor = GratiaTheme.colors.glassBorder,
                        focusedTextColor = GratiaTheme.colors.textPrimary,
                        unfocusedTextColor = GratiaTheme.colors.textPrimary
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newName.isNotBlank()) {
                            scope.launch {
                                playlistDao.insertPlaylist(playlist.copy(name = newName.trim(), updatedAt = System.currentTimeMillis()))
                                withContext(Dispatchers.Main) {
                                    android.widget.Toast.makeText(context, "Playlist renamed to ${newName.trim()}", android.widget.Toast.LENGTH_SHORT).show()
                                }
                                showRenameDialog = false
                            }
                        }
                    }
                ) {
                    Text("Save", color = GratiaTheme.colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = GratiaTheme.colors.textSecondary)
                }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface)
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { GratiaText("Delete Playlist", style = GratiaTheme.typography.title, color = GratiaTheme.colors.textPrimary) },
            text = { GratiaText("Are you sure you want to delete '${playlist.name}'? This action cannot be undone.", style = GratiaTheme.typography.body, color = GratiaTheme.colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                com.gratia.music.ui.components.PlaylistCoverStorage.deleteCovers(context, playlist.id)
                            }
                            playlistDao.deletePlaylist(playlist)
                            withContext(Dispatchers.Main) { 
                                android.widget.Toast.makeText(context, "Playlist deleted", android.widget.Toast.LENGTH_SHORT).show()
                                onBack() 
                            }
                        }
                    }
                ) {
                    Text("Delete", color = GratiaTheme.colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = GratiaTheme.colors.textSecondary)
                }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface)
        )
    }
}
