/*
 * Adapted from SimpMusic (https://github.com/maxrave-dev/SimpMusic)
 * Copyright (C) Nguyen Duc Tuan
 * Licensed under GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.data.model.SongEntity
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

val SimpCardShape = RoundedCornerShape(20.dp)
private val SimpArtworkShape = RoundedCornerShape(8.dp)

data class SimpArtworkPreview(
    val path: String?,
    val title: String,
    val artist: String = "",
    val fallbackUrl: String? = null,
    val coverSource: String? = null,
)

data class SimpCollectionPreview(
    val count: Int,
    val artworks: List<SimpArtworkPreview>,
)

data class SimpOfflineCachePreview(
    val cachedAudioCount: Int,
    val cachedAudioBytes: Long,
    val distinctLyricsSongCount: Int,
    val lyricsVersionCount: Int,
    val artworks: List<SimpArtworkPreview>,
)

data class SimpLibraryOverview(
    val favorite: SimpCollectionPreview,
    val mostPlayed: SimpCollectionPreview,
    val savedArtists: SimpCollectionPreview,
    val downloaded: SimpCollectionPreview,
    val cached: SimpOfflineCachePreview,
)

/**
 * Filter pill modeled directly after SimpMusic's `Chip.kt`.
 */
@Composable
fun SimpChip(
    isSelected: Boolean,
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) GratiaTheme.colors.accent else GratiaTheme.colors.surface,
        label = "chipBg",
    )
    val labelColor by animateColorAsState(
        targetValue = if (isSelected) Color.Black else GratiaTheme.colors.textPrimary,
        label = "chipFg",
    )
    val borderColor = if (isSelected) Color.Transparent else GratiaTheme.colors.glassBorder
    val glassState = LocalLiquidGlassState.current

    if (glassState.isActive) {
        val accent = GratiaTheme.colors.accent
        Box(
            modifier = modifier
                .height(34.dp)
                .liquidGlassChrome(
                    shape = CircleShape,
                    preset = GlassPreset.FILTER_CHIP,
                    tintColor = if (isSelected) accent.copy(alpha = 0.24f) else Color.Unspecified,
                    useBackdropCapture = false,
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontFamily = Inter,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 13.sp,
                color = if (isSelected) accent else GratiaTheme.colors.textPrimary,
                maxLines = 1,
            )
        }
        return
    }

    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        ElevatedFilterChip(
            selected = isSelected,
            onClick = onClick,
            shape = CircleShape,
            border = FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = isSelected,
                borderColor = borderColor,
                selectedBorderColor = Color.Transparent,
                borderWidth = 1.dp,
            ),
            colors = FilterChipDefaults.elevatedFilterChipColors(
                containerColor = containerColor,
                selectedContainerColor = containerColor,
                labelColor = labelColor,
                selectedLabelColor = labelColor,
            ),
            elevation = FilterChipDefaults.elevatedFilterChipElevation(elevation = 0.dp),
            label = {
                Text(
                    text = text,
                    fontFamily = Inter,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            },
            modifier = modifier.height(34.dp),
        )
    }
}

/**
 * SimpMusic's `LibraryTilingBox` adapted strictly to real Gratia DB and storage records.
 *
 * - Wide Favorites card with 3-slot fanned sleeves (or empty dashed sleeves).
 * - Optional Wide Most Played / Replay Stats card ONLY when real plays exist.
 * - 2x2 Grid:
 *   - Saved Artists (circular sleeves — never mislabeled as FOLLOWED).
 *   - Most Played (real played tracks with playCount > 0).
 *   - Downloaded (offline-verified downloads only).
 *   - Offline Cache (cleanly separates cached audio tracks from distinct songs with lyrics).
 */
@Composable
fun SimpLibraryTilingBox(
    overview: SimpLibraryOverview,
    onOpenFavorites: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenSavedArtists: () -> Unit,
    onOpenMostPlayed: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenOfflineCache: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardColor = GratiaTheme.colors.surface
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SimpWideCard(
            title = "Favorites",
            subtitle = if (overview.favorite.count == 0) {
                "Songs you mark as favorite appear here"
            } else {
                pluralLabel(overview.favorite.count, "song", "songs")
            },
            artworks = overview.favorite.artworks,
            container = cardColor,
            onClick = onOpenFavorites,
        )

        if (overview.mostPlayed.count > 0) {
            SimpWideCard(
                title = "Listening Stats",
                subtitle = "Real playback history & top tracks",
                artworks = overview.mostPlayed.artworks,
                container = cardColor,
                onClick = onOpenStats,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SimpCollectionCard(
                title = "Saved Artists",
                countText = if (overview.savedArtists.count == 0) {
                    "None saved"
                } else {
                    pluralLabel(overview.savedArtists.count, "artist", "artists")
                },
                artworks = overview.savedArtists.artworks,
                round = true,
                container = cardColor,
                modifier = Modifier.weight(1f),
                onClick = onOpenSavedArtists,
            )
            SimpCollectionCard(
                title = "Most Played",
                countText = if (overview.mostPlayed.count == 0) {
                    "No plays yet"
                } else {
                    pluralLabel(overview.mostPlayed.count, "track", "tracks")
                },
                artworks = overview.mostPlayed.artworks,
                round = false,
                container = cardColor,
                modifier = Modifier.weight(1f),
                onClick = onOpenMostPlayed,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SimpCollectionCard(
                title = "Downloaded",
                countText = if (overview.downloaded.count == 0) {
                    "No downloads"
                } else {
                    pluralLabel(overview.downloaded.count, "track", "tracks")
                },
                artworks = overview.downloaded.artworks,
                round = false,
                container = cardColor,
                modifier = Modifier.weight(1f),
                onClick = onOpenDownloads,
            )
            val cache = overview.cached
            val context = androidx.compose.ui.platform.LocalContext.current
            val cacheSubtitle = if (cache.cachedAudioCount == 0) {
                "No cached songs"
            } else {
                val sizeLabel = android.text.format.Formatter.formatShortFileSize(context, cache.cachedAudioBytes)
                "${pluralLabel(cache.cachedAudioCount, "song", "songs")} · $sizeLabel"
            }
            SimpCollectionCard(
                title = "Cached",
                countText = cacheSubtitle,
                artworks = cache.artworks,
                round = false,
                container = cardColor,
                modifier = Modifier.weight(1f),
                onClick = onOpenOfflineCache,
            )
        }
    }
}

@Composable
private fun SimpWideCard(
    title: String,
    subtitle: String,
    artworks: List<SimpArtworkPreview>,
    container: Color,
    onClick: () -> Unit,
) {
    val glassState = LocalLiquidGlassState.current
    val cardBody: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .height(126.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(end = 14.dp),
            ) {
                Text(
                    text = title,
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = GratiaTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    fontFamily = Inter,
                    fontSize = 13.sp,
                    color = GratiaTheme.colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            SimpSleeveFan(
                artworks = artworks,
                slots = 3,
                sleeve = 70.dp,
                spread = 38.dp,
                tilt = 11f,
                round = false,
                ring = container,
                modifier = Modifier.size(width = 146.dp, height = 104.dp),
            )
        }
    }

    if (glassState.isActive) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
                .liquidGlassChrome(
                    shape = SimpCardShape,
                    preset = GlassPreset.PANEL_CARD,
                    useBackdropCapture = false,
                )
                .clickable(onClick = onClick),
        ) {
            cardBody()
        }
    } else {
        Card(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp),
            shape = SimpCardShape,
            colors = CardDefaults.cardColors(containerColor = container),
        ) {
            cardBody()
        }
    }
}

@Composable
private fun SimpCollectionCard(
    title: String,
    countText: String,
    artworks: List<SimpArtworkPreview>,
    round: Boolean,
    container: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val glassState = com.gratia.music.ui.glass.LocalLiquidGlassState.current
    val boxContent: @Composable () -> Unit = {
        Box(
            Modifier
                .fillMaxWidth()
                .height(118.dp),
        ) {
            SimpSleeveFan(
                artworks = artworks,
                slots = 2,
                sleeve = 40.dp,
                spread = 20.dp,
                tilt = 9f,
                round = round,
                ring = container,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp)
                    .size(width = 62.dp, height = 46.dp),
            )
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(14.dp),
            ) {
                Text(
                    text = title,
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = GratiaTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = countText,
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }

    if (glassState.isActive) {
        Box(
            modifier = modifier
                .height(118.dp)
                .liquidGlassChrome(
                    shape = SimpCardShape,
                    preset = GlassPreset.PANEL_CARD,
                    useBackdropCapture = false,
                )
                .clickable(onClick = onClick),
        ) {
            boxContent()
        }
    } else {
        Card(
            onClick = onClick,
            modifier = modifier.height(118.dp),
            shape = SimpCardShape,
            colors = CardDefaults.cardColors(containerColor = container),
        ) {
            boxContent()
        }
    }
}

@Composable
fun SimpSleeveFan(
    artworks: List<SimpArtworkPreview>,
    slots: Int,
    sleeve: Dp,
    spread: Dp,
    tilt: Float,
    round: Boolean,
    ring: Color,
    modifier: Modifier = Modifier,
) {
    val shape = if (round) CircleShape else SimpArtworkShape
    Box(modifier, contentAlignment = Alignment.Center) {
        val covers = artworks.take(slots)
        val count = if (covers.isEmpty()) slots else covers.size
        for (i in 0 until count) {
            val step = i - (count - 1) / 2f
            val placed = Modifier
                .size(sleeve)
                .graphicsLayer {
                    translationX = (spread * step).toPx()
                    rotationZ = tilt * step
                }
            if (covers.isEmpty()) {
                SimpEmptySleeve(shape, placed)
            } else {
                val spec = covers[count - 1 - i]
                CoverArtImage(
                    coverArtPath = spec.path,
                    title = spec.title,
                    artist = spec.artist,
                    size = sleeve,
                    cornerRadius = if (round) sleeve / 2 else 8.dp,
                    fallbackUrl = spec.fallbackUrl,
                    coverSource = spec.coverSource,
                    modifier = placed
                        .clip(shape)
                        .border(2.dp, ring, shape),
                )
            }
        }
    }
}

@Composable
private fun SimpEmptySleeve(
    shape: Shape,
    modifier: Modifier,
) {
    val outline = GratiaTheme.colors.textSecondary.copy(alpha = 0.28f)
    val fill = GratiaTheme.colors.textPrimary.copy(alpha = 0.03f)
    Box(
        modifier.drawBehind {
            val sleeveOutline = shape.createOutline(size, layoutDirection, this)
            drawOutline(sleeveOutline, fill)
            drawOutline(
                outline = sleeveOutline,
                color = outline,
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.5.dp.toPx())),
                ),
            )
        },
    )
}

/**
 * Multi-selection state adapted from SimpMusic `SongSelectionState`.
 */
@Stable
class SimpSongSelectionState(
    private val maxSelection: Int = 25,
) {
    var isActive by mutableStateOf(false)
        private set

    private val _selected = mutableStateListOf<String>()
    val selected: List<String> get() = _selected
    val count: Int get() = _selected.size
    val isFull: Boolean get() = _selected.size >= maxSelection

    fun isSelected(songId: String): Boolean = _selected.contains(songId)

    fun start(songId: String) {
        if (isActive) return
        isActive = true
        add(songId)
    }

    fun toggle(songId: String) {
        if (!isActive) return
        if (_selected.remove(songId)) {
            if (_selected.isEmpty()) exit()
            return
        }
        add(songId)
    }

    fun toggleSelectAll(songIds: List<String>) {
        if (!isActive) return
        val candidates = songIds.filter { it.isNotBlank() }.distinct()
        val allPicked = candidates.isNotEmpty() && candidates.take(maxSelection).all { _selected.contains(it) }
        if (allPicked) {
            _selected.clear()
            return
        }
        for (id in candidates) {
            if (!add(id)) return
        }
    }

    fun exit() {
        isActive = false
        _selected.clear()
    }

    private fun add(songId: String): Boolean {
        if (songId.isBlank() || _selected.contains(songId)) return true
        if (isFull) return false
        _selected.add(songId)
        return true
    }
}

@Composable
fun rememberSimpSongSelectionState(): SimpSongSelectionState = remember { SimpSongSelectionState() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpSongSelectionTopAppBar(
    state: SimpSongSelectionState,
    onSelectAll: () -> Unit,
    onOpenActions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glassState = LocalLiquidGlassState.current
    val contentTint = if (glassState.isActive) {
        com.gratia.music.ui.glass.glassContentColor(glassState.isDark)
    } else {
        GratiaTheme.colors.textPrimary
    }
    com.gratia.music.ui.glass.LiquidGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        preset = GlassPreset.HEADER_CONTROL,
        useBackdropCapture = false,
        normalBackgroundColor = GratiaTheme.colors.surface,
        normalBorderWidth = 0.75.dp,
        normalBorderColor = GratiaTheme.colors.glassBorder,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { state.exit() }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Exit selection",
                    tint = contentTint,
                )
            }
            Text(
                text = pluralLabel(state.count, "song selected", "songs selected"),
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = contentTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onSelectAll) {
                Icon(
                    imageVector = Icons.Rounded.SelectAll,
                    contentDescription = "Select all",
                    tint = contentTint,
                )
            }
            if (state.count > 0) {
                IconButton(onClick = onOpenActions) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Selection actions",
                        tint = contentTint,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpSelectedSongsBottomSheet(
    count: Int,
    onDismiss: () -> Unit,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hideThen: (() -> Unit) -> Unit = { action ->
        scope.launch {
            sheetState.hide()
            onDismiss()
            action()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        contentColor = GratiaTheme.colors.textPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = pluralLabel(count, "song selected", "songs selected"),
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = GratiaTheme.colors.textPrimary,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            HorizontalDivider(color = GratiaTheme.colors.glassBorder)
            Spacer(Modifier.height(4.dp))
            onPlayNext?.let {
                SelectionSheetActionRow(
                    icon = Icons.Rounded.SkipNext,
                    label = "Play Next",
                    onClick = { hideThen(it) },
                )
            }
            onAddToQueue?.let {
                SelectionSheetActionRow(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    label = "Add to Queue",
                    onClick = { hideThen(it) },
                )
            }
            onAddToPlaylist?.let {
                SelectionSheetActionRow(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    label = "Add to Playlist",
                    onClick = { hideThen(it) },
                )
            }
            onToggleFavorite?.let {
                SelectionSheetActionRow(
                    icon = Icons.Rounded.Favorite,
                    label = "Favorite Selected",
                    onClick = { hideThen(it) },
                )
            }
        }
    }
}

@Composable
private fun SelectionSheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = GratiaTheme.colors.textPrimary,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            fontFamily = Inter,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
            color = GratiaTheme.colors.textPrimary,
        )
    }
}

/**
 * Responsive grid sizing adapted from SimpMusic `LibraryGridCells` (~150dp artwork + padding, min 3 cols).
 */
internal object SimpLibraryGridCells : GridCells {
    private val TargetCellWidth = 170.dp

    override fun Density.calculateCrossAxisCellSizes(
        availableSize: Int,
        spacing: Int,
    ): List<Int> {
        val target = TargetCellWidth.roundToPx() + spacing
        val count = ((availableSize + spacing).toFloat() / target).roundToInt().coerceAtLeast(3)
        val usable = availableSize - spacing * (count - 1)
        return List(count) { usable / count + if (it < usable % count) 1 else 0 }
    }
}

@Composable
fun SimpCreatePlaylistGridTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(6.dp),
    ) {
        val accent = GratiaTheme.colors.accent
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .drawBehind {
                    val rad = Math.toRadians(45.0)
                    val dx = cos(rad).toFloat() * size.width / 2f
                    val dy = sin(rad).toFloat() * size.height / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(accent, Color.White.copy(alpha = 0.8f)),
                            start = center - Offset(dx, dy),
                            end = center + Offset(dx, dy),
                        ),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = "Create playlist",
                tint = Color.Black,
                modifier = Modifier.size(44.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Create playlist",
            fontFamily = SpaceGrotesk,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = GratiaTheme.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SimpGridTile(
    title: String,
    subtitle: String,
    artwork: SimpArtworkPreview?,
    circular: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artworkContent: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(6.dp),
    ) {
        val corner = if (circular) 999.dp else 12.dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(if (circular) CircleShape else RoundedCornerShape(corner))
                .background(GratiaTheme.colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            if (artworkContent != null) {
                artworkContent()
            } else {
                CoverArtImage(
                    coverArtPath = artwork?.path,
                    title = artwork?.title ?: title,
                    artist = artwork?.artist.orEmpty(),
                    size = 160.dp,
                    cornerRadius = corner,
                    fallbackUrl = artwork?.fallbackUrl,
                    coverSource = artwork?.coverSource,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            fontFamily = SpaceGrotesk,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = GratiaTheme.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.basicMarquee(iterations = 1),
        )
        Text(
            text = subtitle,
            fontFamily = Inter,
            fontSize = 12.sp,
            color = GratiaTheme.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

fun SongEntity.toArtworkPreview(): SimpArtworkPreview =
    SimpArtworkPreview(
        path = coverArtPath ?: artworkUrl,
        title = title,
        artist = artist,
        fallbackUrl = artworkUrl,
        coverSource = coverSource,
    )

fun pluralLabel(count: Int, singular: String, plural: String): String =
    "$count ${if (count == 1) singular else plural}"
