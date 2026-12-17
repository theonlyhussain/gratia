package com.gratia.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.gratia.music.GratiaApp
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.components.CollectionDetailActions
import com.gratia.music.ui.components.CollectionDetailHeader
import com.gratia.music.ui.components.CollectionDetailHero
import com.gratia.music.ui.components.CollectionTrackRow
import com.gratia.music.ui.theme.GratiaTheme

/**
 * The offline album page — the reference design for every collection page.
 *
 * Back control, centered square sleeve, title, artist, Play/Shuffle, then the
 * tracks. Local files keep their own artwork in the rows: only a remote
 * streamed track drops the thumbnail, and [CollectionTrackRow] decides that
 * from the song's origin.
 */
@Composable
fun AlbumDetailScreen(
    albumName: String,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(context) }
    val onlineDataEnabled by settingsDataStore.onlineDataEnabledFlow.collectAsState(initial = true)
    val isOnline by com.gratia.music.data.network.NetworkMonitor.isOnline.collectAsState()
    val isEffectiveOffline = com.gratia.music.data.local.LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)

    val songRepo = remember { SongRepository(GratiaApp.instance.database.songDao()) }
    val allSongs by songRepo.getAllSongs().collectAsState(initial = emptyList())
    val albumSongs = remember(allSongs, albumName, isEffectiveOffline, context) {
        allSongs.filter {
            it.album == albumName &&
                (!isEffectiveOffline || com.gratia.music.data.local.LocalAudioAvailability.isAudioPlayableOffline(it, context))
        }.sortedBy { it.title }
    }

    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()

    val artistName = albumSongs.firstOrNull()?.artist ?: "Unknown Artist"
    val coverArtPath = albumSongs.firstOrNull()?.coverArtPath
    val bottomInset = LocalBottomPadding.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
    ) {
        CollectionDetailHeader(onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = GratiaTheme.spacing.small,
                bottom = bottomInset + GratiaTheme.spacing.heroLarge
            )
        ) {
            item(key = "hero") {
                CollectionDetailHero(
                    artwork = coverArtPath,
                    title = albumName,
                    subtitle = artistName,
                )
            }

            item(key = "actions") {
                Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))
                // The offline album's one primary action, exactly as the
                // reference screen has it: a wide Play, no extra pill.
                CollectionDetailActions(
                    onPlay = {
                        albumSongs.firstOrNull()?.let {
                            playerViewModel.playSong(it, albumSongs, PlaybackOrigin.ALBUM, contextTitle = albumName)
                        }
                    },
                )
                Spacer(Modifier.height(GratiaTheme.spacing.mediumSmall))
            }

            itemsIndexed(albumSongs, key = { _, s -> s.id }) { index, song ->
                CollectionTrackRow(
                    song = song,
                    index = index,
                    isActive = currentSong?.id == song.id,
                    isPlaying = currentSong?.id == song.id && isPlaying,
                    onClick = { playerViewModel.playSong(song, albumSongs, PlaybackOrigin.ALBUM, contextTitle = albumName) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GratiaTheme.spacing.small)
                )
            }
        }
    }
}
