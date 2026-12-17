/*
 * Adapted from SimpMusic (https://github.com/maxrave-dev/SimpMusic)
 * Copyright (C) Nguyen Duc Tuan
 * Licensed under GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.screens

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import com.gratia.music.GratiaApp
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.network.NetworkMonitor
import com.gratia.music.data.repository.ArtistImageRetryPolicy
import com.gratia.music.data.repository.ArtistInfo
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.data.repository.ArtistInfoRepository
import com.gratia.music.data.repository.ArtistRepository
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.player.PlaybackOrigin
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.LocalSnackbarHostState
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.ui.components.PLAYER_ARTWORK_PX
import com.gratia.music.ui.components.EmptyStateView
import com.gratia.music.ui.components.SongRow
import com.gratia.music.ui.components.pluralLabel
import com.gratia.music.ui.components.rememberArtworkRequest
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import com.gratia.music.utils.ArtistParser
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ArtistDetailScreen(
    artistName: String,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit,
    onNavigateToAlbum: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = LocalSnackbarHostState.current
    val db = remember { GratiaApp.instance.database }
    val songRepo = remember { SongRepository(db.songDao()) }
    val artistRepo = remember { ArtistRepository(db.artistDao()) }
    val settingsDataStore = remember { SettingsDataStore(context) }

    val allSongs by songRepo.getAllSongs().collectAsState(initial = emptyList())
    val artistEntity by remember(artistName) { artistRepo.getArtistFlow(artistName) }
        .collectAsState(initial = null)
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val onlineDataEnabled by settingsDataStore.onlineDataEnabledFlow.collectAsState(initial = true)
    val isOnline by NetworkMonitor.isOnline.collectAsState()
    val isEffectiveOffline = LocalAudioAvailability.isEffectiveOffline(isOnline, onlineDataEnabled)

    var artistInfo by remember(artistName) { mutableStateOf<ArtistInfo?>(null) }
    var showEditSheet by remember { mutableStateOf(false) }
    var showAllPopular by remember(artistName) { mutableStateOf(false) }

    LaunchedEffect(artistName, isEffectiveOffline) {
        if (!isEffectiveOffline) {
            artistInfo = ArtistInfoRepository.getArtistInfo(artistName)
        }
    }

    val artistSongs = remember(allSongs, artistName, isEffectiveOffline, context) {
        val matched = allSongs.filter { song ->
            ArtistParser.artistsMatch(song, artistName)
        }
        if (isEffectiveOffline) {
            matched.filter { LocalAudioAvailability.isAudioPlayableOffline(it, context) }
        } else {
            matched
        }
    }

    val popularTracks = remember(artistSongs) {
        artistSongs.sortedWith(
            compareByDescending<SongEntity> { it.playCount }
                .thenBy { it.album ?: "" }
                .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                .thenBy { it.title.lowercase() },
        )
    }

    val albums = remember(artistSongs) {
        artistSongs
            .groupBy { it.album?.takeIf { a -> a.isNotBlank() } ?: "Singles & Other Tracks" }
            .entries
            .map { (albumTitle, tracks) ->
                LocalArtistAlbum(
                    title = albumTitle,
                    tracks = tracks.sortedWith(compareBy({ it.discNumber ?: 0 }, { it.trackNumber ?: Int.MAX_VALUE }, { it.title })),
                    year = tracks.firstNotNullOfOrNull { it.releaseDate?.take(4) },
                    coverSong = tracks.firstOrNull { it.coverArtPath != null || it.artworkUrl != null } ?: tracks.first(),
                )
            }
            .sortedBy { it.title.lowercase() }
    }

    val validLocalPicturePath = remember(artistEntity?.localPicturePath, context) {
        val raw = artistEntity?.localPicturePath
        if (ArtistImageRetryPolicy.isLocalPictureReadable(context, raw)) raw else null
    }
    // Never substitute an album cover as the artist portrait; use only verified artist art or clean monogram placeholder.
    val heroArtPath = validLocalPicturePath
        ?: artistEntity?.pictureUrl?.takeIf { it.isNotBlank() }
        ?: artistInfo?.pictureUrl?.takeIf { it.isNotBlank() }
    val heroRequest = rememberArtworkRequest(
        coverArtPath = heroArtPath,
        sizePx = PLAYER_ARTWORK_PX,
        crossfadeMs = 450,
        fallbackUrl = artistEntity?.pictureUrl?.takeIf { it.isNotBlank() }
            ?: artistInfo?.pictureUrl?.takeIf { it.isNotBlank() },
    )

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val saved = artistRepo.saveCustomImageFromUri(context, artistName, uri)
                if (!saved) {
                    artistRepo.updateCustomImage(artistName, uri.toString())
                }
            }
        }
        showEditSheet = false
    }

    val listState = rememberLazyListState()
    val showCollapsedTopBar by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 380
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = LocalBottomPadding.current + 40.dp),
        ) {
            // ── Immersive SimpMusic Artist Hero Header ──────────────────────
            item(key = "hero") {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .heightIn(min = 300.dp, max = 420.dp)
                            .clipToBounds(),
                    ) {
                        if (heroRequest != null) {
                            SubcomposeAsyncImage(
                                model = heroRequest,
                                contentDescription = artistName,
                                contentScale = ContentScale.Crop,
                                loading = {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(GratiaTheme.colors.surface),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = artistName.take(1).uppercase(),
                                            fontFamily = SpaceGrotesk,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 84.sp,
                                            color = GratiaTheme.colors.textSecondary.copy(alpha = 0.25f),
                                        )
                                    }
                                },
                                error = {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(GratiaTheme.colors.surface),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = artistName.take(1).uppercase(),
                                            fontFamily = SpaceGrotesk,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 84.sp,
                                            color = GratiaTheme.colors.textSecondary.copy(alpha = 0.25f),
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                            // Bottom 160dp soft blur melt matching SimpMusic's ArtistScreen.
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                AsyncImage(
                                    model = heroRequest,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                        .drawWithContent {
                                            drawContent()
                                            drawRect(
                                                brush = Brush.verticalGradient(
                                                    colors = listOf(Color.Transparent, Color.Black),
                                                    startY = (size.height - 160.dp.toPx()).coerceAtLeast(0f),
                                                    endY = size.height,
                                                ),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                        .blur(28.dp),
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(GratiaTheme.colors.surface),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = artistName.take(1).uppercase(),
                                    fontFamily = SpaceGrotesk,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 84.sp,
                                    color = GratiaTheme.colors.textSecondary.copy(alpha = 0.25f),
                                )
                            }
                        }

                        // Contrast scrim melting smoothly into page background
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.75f)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.55f to GratiaTheme.colors.background.copy(alpha = 0.58f),
                                        1f to GratiaTheme.colors.background,
                                    ),
                                ),
                        )

                        // Floating navigation + photo edit controls
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .align(Alignment.TopCenter),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val glassActive = LocalLiquidGlassState.current.isActive
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier
                                    .size(44.dp)
                                    .then(
                                        if (glassActive) {
                                            Modifier.liquidGlassChrome(
                                                shape = CircleShape,
                                                preset = GlassPreset.HEADER_CONTROL,
                                                tintColor = Color.Black.copy(alpha = 0.25f),
                                            )
                                        } else {
                                            Modifier
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.45f))
                                        }
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = Color.White,
                                )
                            }
                            IconButton(
                                onClick = { showEditSheet = true },
                                modifier = Modifier
                                    .size(44.dp)
                                    .then(
                                        if (glassActive) {
                                            Modifier.liquidGlassChrome(
                                                shape = CircleShape,
                                                preset = GlassPreset.HEADER_CONTROL,
                                                tintColor = Color.Black.copy(alpha = 0.25f),
                                            )
                                        } else {
                                            Modifier
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.45f))
                                        }
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CameraAlt,
                                    contentDescription = "Edit artist image",
                                    tint = Color.White,
                                )
                            }
                        }

                        // Artist Name & Real Library Meta centered at bottom of hero
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = artistName,
                                fontFamily = SpaceGrotesk,
                                fontWeight = FontWeight.Bold,
                                fontSize = 32.sp,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            val realCounts = buildList {
                                add(pluralLabel(artistSongs.size, "song", "songs"))
                                if (albums.isNotEmpty()) add(pluralLabel(albums.size, "album", "albums"))
                                if (isEffectiveOffline) add("Offline")
                            }.joinToString(" · ")
                            Text(
                                text = realCounts,
                                fontFamily = Inter,
                                fontSize = 13.sp,
                                color = Color.White.copy(alpha = 0.78f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    // ── SimpMusic Action Row: [Queue] [Play/Shuffle] [Shuffle] ─
                    if (popularTracks.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Add All to Queue
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, GratiaTheme.colors.accent, CircleShape)
                                    .clickable {
                                        popularTracks.forEach(playerViewModel::addToQueue)
                                        scope.launch {
                                            snackbarHostState.showSnackbar("Queued ${pluralLabel(popularTracks.size, "song", "songs")} by $artistName")
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    contentDescription = "Add all to queue",
                                    tint = GratiaTheme.colors.accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }

                            // Primary Play circle (SimpMusic hero pill proportions)
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(GratiaTheme.colors.accent)
                                    .clickable {
                                        val first = popularTracks.first()
                                        playerViewModel.playSong(
                                            song = first,
                                            songQueue = popularTracks,
                                            origin = PlaybackOrigin.ARTIST,
                                            contextTitle = artistName,
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Play",
                                    tint = Color.Black,
                                    modifier = Modifier.size(34.dp),
                                )
                            }

                            // Shuffle
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, GratiaTheme.colors.accent, CircleShape)
                                    .clickable {
                                        val shuffled = popularTracks.shuffled()
                                        playerViewModel.playSong(
                                            song = shuffled.first(),
                                            songQueue = shuffled,
                                            origin = PlaybackOrigin.ARTIST,
                                            contextTitle = artistName,
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shuffle,
                                    contentDescription = "Shuffle",
                                    tint = GratiaTheme.colors.accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (popularTracks.isEmpty()) {
                item(key = "empty_artist_songs") {
                    Box(modifier = Modifier.padding(top = 24.dp, start = 24.dp, end = 24.dp)) {
                        EmptyStateView(
                            icon = Icons.Default.MusicNote,
                            headline = if (isEffectiveOffline) "No Playable Offline Tracks" else "No Tracks Found",
                            description = if (isEffectiveOffline) {
                                "Download tracks or import local music for $artistName to play while offline."
                            } else {
                                "No songs credited to $artistName were found in your library."
                            },
                        )
                    }
                }
            } else {
                // ── Popular / Top Tracks ────────────────────────────────────
                item(key = "popular_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Popular",
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = GratiaTheme.colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        if (popularTracks.size > 5) {
                            TextButton(onClick = { showAllPopular = !showAllPopular }) {
                                Text(
                                    text = if (showAllPopular) "Show less" else "See all (${popularTracks.size})",
                                    fontFamily = Inter,
                                    fontSize = 13.sp,
                                    color = GratiaTheme.colors.accent,
                                )
                            }
                        }
                    }
                }

                val shownPopular = if (showAllPopular) popularTracks else popularTracks.take(5)
                itemsIndexed(shownPopular, key = { _, song -> "pop_${song.id}" }) { idx, song ->
                    SongRow(
                        song = song,
                        index = idx,
                        isActive = currentSong?.id == song.id,
                        isPlaying = currentSong?.id == song.id && isPlaying,
                        onClick = {
                            playerViewModel.playSong(
                                song = song,
                                songQueue = popularTracks,
                                origin = PlaybackOrigin.ARTIST,
                                contextTitle = artistName,
                            )
                        },
                    )
                }

                // ── Albums Horizontal Shelf (SimpMusic style) ───────────────
                val realAlbums = albums.filter { it.title != "Singles & Other Tracks" }
                if (realAlbums.isNotEmpty()) {
                    item(key = "albums_shelf") {
                        Column(modifier = Modifier.padding(top = 18.dp)) {
                            Text(
                                text = "Albums",
                                fontFamily = SpaceGrotesk,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                color = GratiaTheme.colors.textPrimary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(realAlbums, key = { "alb_card_${it.title}" }) { album ->
                                    Column(
                                        modifier = Modifier
                                            .width(156.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                if (onNavigateToAlbum != null) {
                                                    onNavigateToAlbum(album.title)
                                                } else {
                                                    val first = album.tracks.firstOrNull()
                                                    if (first != null) {
                                                        playerViewModel.playSong(first, album.tracks, origin = PlaybackOrigin.ALBUM, contextTitle = album.title)
                                                    }
                                                }
                                            }
                                            .padding(4.dp),
                                    ) {
                                        CoverArtImage(
                                            coverArtPath = album.coverSong.coverArtPath ?: album.coverSong.artworkUrl,
                                            title = album.title,
                                            artist = artistName,
                                            size = 148.dp,
                                            cornerRadius = 12.dp,
                                            fallbackUrl = album.coverSong.artworkUrl,
                                            coverSource = album.coverSong.coverSource,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = album.title,
                                            fontFamily = SpaceGrotesk,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            color = GratiaTheme.colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val meta = listOfNotNull(
                                            album.year,
                                            pluralLabel(album.tracks.size, "song", "songs"),
                                        ).joinToString(" · ")
                                        Text(
                                            text = meta,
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
                }

                // ── Expandable Album Tracklists ─────────────────────────────
                item(key = "tracklists_header") {
                    Text(
                        text = "Discography",
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = GratiaTheme.colors.textPrimary,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 6.dp),
                    )
                }

                items(albums, key = { "grp_${it.title}" }) { album ->
                    LocalArtistAlbumGroup(
                        album = album,
                        currentSongId = currentSong?.id,
                        isPlaying = isPlaying,
                        onPlayTrack = { track ->
                            playerViewModel.playSong(
                                song = track,
                                songQueue = album.tracks,
                                origin = PlaybackOrigin.ALBUM,
                                contextTitle = album.title,
                            )
                        },
                        onOpenAlbum = onNavigateToAlbum,
                    )
                }

                // ── About Card (when real bio exists) ───────────────────────
                val bio = artistInfo?.biography?.takeIf { it.isNotBlank() }
                if (bio != null) {
                    item(key = "about_artist") {
                        Text(
                            text = "About",
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = GratiaTheme.colors.textPrimary,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 8.dp),
                        )
                        ElevatedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = GratiaTheme.colors.surface),
                        ) {
                            Text(
                                text = bio,
                                fontFamily = Inter,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                color = GratiaTheme.colors.textSecondary,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }
            }
        }

        // ── SimpMusic Collapsing TopAppBar on Scroll ────────────────────────
        AnimatedVisibility(
            visible = showCollapsedTopBar,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = {
                    Text(
                        text = artistName,
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = GratiaTheme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    com.gratia.music.ui.components.CollectionHeaderButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        onClick = onBack,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                },
                actions = {
                    com.gratia.music.ui.components.CollectionHeaderButton(
                        icon = Icons.Default.Edit,
                        contentDescription = "Edit photo",
                        onClick = { showEditSheet = true },
                        modifier = Modifier.padding(end = 8.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = GratiaTheme.colors.background.copy(alpha = 0.94f),
                ),
            )
        }
    }

    if (showEditSheet) {
        ModalBottomSheet(
            onDismissRequest = { showEditSheet = false },
            containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Artist Photo",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = GratiaTheme.colors.textPrimary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                HorizontalDivider(color = GratiaTheme.colors.glassBorder)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { photoPicker.launch("image/*") }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, tint = GratiaTheme.colors.accent)
                    Text("Choose Photo from Device", fontFamily = Inter, color = GratiaTheme.colors.textPrimary)
                }
                if (artistEntity?.localPicturePath != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                scope.launch { artistRepo.resetToDefaultImage(artistName) }
                                showEditSheet = false
                            }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = GratiaTheme.colors.textSecondary)
                        Text("Reset to Default Artwork", fontFamily = Inter, color = GratiaTheme.colors.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalArtistAlbumGroup(
    album: LocalArtistAlbum,
    currentSongId: String?,
    isPlaying: Boolean,
    onPlayTrack: (SongEntity) -> Unit,
    onOpenAlbum: ((String) -> Unit)?,
) {
    var expanded by remember(album.title) { mutableStateOf(true) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        color = GratiaTheme.colors.surface.copy(alpha = 0.55f),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArtImage(
                    coverArtPath = album.coverSong.coverArtPath ?: album.coverSong.artworkUrl,
                    title = album.title,
                    artist = album.coverSong.artist,
                    size = 48.dp,
                    cornerRadius = 10.dp,
                    fallbackUrl = album.coverSong.artworkUrl,
                    coverSource = album.coverSong.coverSource,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = album.title,
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = GratiaTheme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = listOfNotNull(
                        album.year,
                        pluralLabel(album.tracks.size, "song", "songs"),
                    ).joinToString(" · ")
                    Text(
                        text = meta,
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
                if (onOpenAlbum != null && album.title != "Singles & Other Tracks") {
                    TextButton(onClick = { onOpenAlbum(album.title) }) {
                        Text("Open", fontFamily = Inter, fontSize = 12.sp, color = GratiaTheme.colors.accent)
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse album" else "Expand album",
                    tint = GratiaTheme.colors.textSecondary,
                )
            }
            if (expanded) {
                album.tracks.forEachIndexed { idx, song ->
                    SongRow(
                        song = song,
                        index = idx,
                        isActive = currentSongId == song.id,
                        isPlaying = currentSongId == song.id && isPlaying,
                        showArtwork = false,
                        onClick = { onPlayTrack(song) },
                    )
                }
            }
        }
    }
}

private data class LocalArtistAlbum(
    val title: String,
    val tracks: List<SongEntity>,
    val year: String?,
    val coverSong: SongEntity,
)
