package com.gratia.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.PlaylistEntity
import com.gratia.music.ui.components.CollageArtwork
import com.gratia.music.ui.components.EmptyStateView
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.GratiaIcon
import com.gratia.music.ui.components.GratiaCard
import com.gratia.music.ui.components.GratiaCardStatic
import com.gratia.music.ui.components.clickableWithScale
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.launch
import java.util.UUID
import java.io.File

@Composable
fun PlaylistsScreen(
    autoOpenCreate: Boolean = false,
    onNavigateToPlaylist: (String) -> Unit,
    /** Create-flow continuation: opens the new playlist with Add Music showing (playlist spec 16). */
    onNavigateToAddMusic: (String) -> Unit = onNavigateToPlaylist
) {
    val playlistDao = remember { GratiaApp.instance.database.playlistDao() }
    val playlists by playlistDao.getAllPlaylists().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var showCreateDialog by remember { mutableStateOf(autoOpenCreate) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            GratiaText(
                text = "Playlists",
                style = GratiaTheme.typography.largeTitle,
                color = GratiaTheme.colors.textPrimary,
                modifier = Modifier.padding(
                    start = GratiaTheme.spacing.large,
                    top = GratiaTheme.spacing.mediumLarge,
                    end = GratiaTheme.spacing.large,
                    bottom = GratiaTheme.spacing.small
                )
            )

            if (playlists.isEmpty()) {
                // An intentional empty state (playlist spec 15): the section is
                // named, its emptiness is said plainly, and the one action that
                // matters is offered in place — not left to a floating button.
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    EmptyStateView(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        headline = "No playlists yet",
                        description = "Create your first playlist to save the songs you love.",
                        actionLabel = "Create Playlist",
                        onActionClick = { showCreateDialog = true }
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = GratiaTheme.spacing.large,
                        end = GratiaTheme.spacing.large,
                        top = GratiaTheme.spacing.medium,
                        bottom = com.gratia.music.ui.LocalBottomPadding.current + GratiaTheme.spacing.heroLarge
                    ),
                    verticalArrangement = Arrangement.spacedBy(GratiaTheme.spacing.mediumSmall)
                ) {
                    items(playlists) { playlist ->
                        PlaylistRow(
                            playlist = playlist,
                            onClick = { onNavigateToPlaylist(playlist.id) }
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                // Computed, not hardcoded (insets spec 24/25): the shared inset
                // already contains the navigation bar plus the mini player when
                // one is showing, so the button stays reachable in both
                // navigation modes and at every screen height.
                .padding(bottom = com.gratia.music.ui.LocalBottomPadding.current + 24.dp, end = GratiaTheme.spacing.large)
                .size(56.dp)
                .clip(GratiaTheme.shapes.extraLarge)
                .background(GratiaTheme.colors.accent)
                .clickableWithScale(onClick = { showCreateDialog = true }),
            contentAlignment = Alignment.Center
        ) {
            GratiaIcon(
                imageVector = Icons.Default.Add,
                contentDescription = "Create Playlist",
                tint = GratiaTheme.colors.background
            )
        }

        if (showCreateDialog) {
            com.gratia.music.ui.components.PlaylistEditorSheet(
                initialSong = null,
                onDismiss = { showCreateDialog = false },
                onSave = { name, description, uri ->
                    scope.launch {
                        val newId = UUID.randomUUID().toString()
                        val savedCover = uri?.let {
                            com.gratia.music.ui.components.PlaylistCoverStorage.persistCustomCover(context, newId, it)
                        }
                        playlistDao.insertPlaylist(
                            PlaylistEntity(
                                id = newId,
                                name = name,
                                description = description.ifBlank { null },
                                coverArtUri = savedCover,
                                createdAt = System.currentTimeMillis(),
                            )
                        )
                        showCreateDialog = false
                        android.widget.Toast.makeText(context, "Playlist '$name' created", android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                onAddMusic = { name, description, uri ->
                    scope.launch {
                        val newId = UUID.randomUUID().toString()
                        val savedCover = uri?.let {
                            com.gratia.music.ui.components.PlaylistCoverStorage.persistCustomCover(context, newId, it)
                        }
                        playlistDao.insertPlaylist(
                            PlaylistEntity(
                                id = newId,
                                name = name,
                                description = description.ifBlank { null },
                                coverArtUri = savedCover,
                                createdAt = System.currentTimeMillis(),
                            )
                        )
                        showCreateDialog = false
                        android.widget.Toast.makeText(context, "Playlist '$name' created", android.widget.Toast.LENGTH_SHORT).show()
                        // Straight into Add Music for the new playlist — no
                        // ambiguous blank page in between (playlist spec 16/27).
                        onNavigateToAddMusic(newId)
                    }
                }
            )
        }
    }
}

@Composable
fun PlaylistRow(playlist: PlaylistEntity, onClick: () -> Unit) {
    val playlistDao = remember { GratiaApp.instance.database.playlistDao() }
    val songs by playlistDao.getSongsForPlaylist(playlist.id).collectAsState(initial = emptyList())

    GratiaCardStatic(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickableWithScale(onClick = onClick)
                .padding(GratiaTheme.spacing.mediumSmall),
            verticalAlignment = Alignment.CenterVertically
        ) {
            com.gratia.music.ui.components.PlaylistArtwork(
                playlist = playlist,
                songs = songs,
                size = 56.dp,
                cornerRadius = 12.dp,
                sizePx = com.gratia.music.ui.components.ROW_ARTWORK_PX,
            )
            Spacer(Modifier.width(GratiaTheme.spacing.mediumLarge))
            Column {
                GratiaText(
                    text = playlist.name,
                    style = GratiaTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    color = GratiaTheme.colors.textPrimary
                )
                GratiaText(
                    text = "${songs.size} songs",
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.textSecondary
                )
            }
        }
    }
}
