package com.gratia.music.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cached
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.GratiaApp
import com.gratia.music.data.CacheManager
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.player.PlaybackAudioCache
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class StorageClearTarget {
    NONE,
    PLAYBACK_CACHE,
    ARTWORK_CACHE,
}

@Composable
fun StorageScreen(
    onNavigateBack: () -> Unit,
    onNavigateToDownloads: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cacheManager = remember(context) { CacheManager(context) }
    val settingsDataStore = remember(context) { SettingsDataStore(context) }
    val db = remember { GratiaApp.instance.database }
    val songRepository = remember(db) { SongRepository(db.songDao()) }

    val downloads by songRepository.getDownloaded().collectAsState(initial = emptyList())
    val cachedAudioEntries by db.cachedAudioDao().observeCompleteCachedAudio().collectAsState(initial = emptyList())

    var artworkCacheSize by remember { mutableStateOf(0L) }
    var coilCacheSize by remember { mutableStateOf(0L) }
    var playbackAudioCacheSize by remember { mutableStateOf(0L) }
    var downloadedBytesOnDisk by remember { mutableStateOf(0L) }

    val cacheLimitMb by settingsDataStore.cacheLimitMbFlow.collectAsState(initial = 500)
    var clearTarget by remember { mutableStateOf(StorageClearTarget.NONE) }

    fun refreshSizes() {
        scope.launch {
            artworkCacheSize = cacheManager.getArtworkCacheSize()
            coilCacheSize = cacheManager.getCoilCacheSize()
            playbackAudioCacheSize = cacheManager.getPlaybackAudioCacheSize()
            downloadedBytesOnDisk = withContext(Dispatchers.IO) {
                downloads.sumOf { song ->
                    val path = song.downloadPath
                    val onDisk = if (!path.isNullOrBlank()) File(path).takeIf { it.isFile }?.length() else null
                    onDisk ?: song.fileSizeBytes ?: 0L
                }
            }
        }
    }

    LaunchedEffect(downloads) {
        refreshSizes()
    }

    val totalArtworkAndAppCache = artworkCacheSize + coilCacheSize
    val totalOccupiedBytes = downloadedBytesOnDisk + playbackAudioCacheSize + totalArtworkAndAppCache
    val bottomInset = LocalBottomPadding.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = bottomInset + 32.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .size(36.dp)
                    .border(0.5.dp, GratiaTheme.colors.glassBorder, CircleShape)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    modifier = Modifier.size(18.dp),
                    tint = GratiaTheme.colors.textPrimary
                )
            }
            Text(
                text = "Storage & Cache",
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                color = GratiaTheme.colors.textPrimary
            )
        }

        // App Storage Overview
        StorageSectionLabel("APP STORAGE")
        StorageGroupCard {
            StorageRowItem(
                icon = Icons.Default.Storage,
                title = "Total App Data Managed",
                subtitle = "Downloads + playback cache + artwork cache",
                trailingValue = Formatter.formatFileSize(context, totalOccupiedBytes),
                onClick = null
            )
        }

        Spacer(Modifier.height(22.dp))

        // Permanent Offline Music vs Temporary Cache
        StorageSectionLabel("OFFLINE & DOWNLOADS")
        StorageGroupCard {
            StorageRowItem(
                icon = Icons.Default.DownloadDone,
                title = "Downloaded Songs (Permanent)",
                subtitle = if (downloads.isEmpty()) {
                    "No tracks downloaded for offline playback"
                } else {
                    "${downloads.size} tracks saved intentionally — not removed by cache cleanup"
                },
                trailingValue = Formatter.formatFileSize(context, downloadedBytesOnDisk),
                onClick = onNavigateToDownloads
            )
            StorageDivider()
            StorageRowItem(
                icon = Icons.Default.PhoneAndroid,
                title = "Local Device Music",
                subtitle = "Indexed from device storage and never deleted by Gratia",
                trailingValue = null,
                onClick = null
            )
        }

        Spacer(Modifier.height(22.dp))

        StorageSectionLabel("TEMPORARY CACHES")
        StorageGroupCard {
            StorageRowItem(
                icon = Icons.Default.Cached,
                title = "Playback Audio Cache",
                subtitle = "${cachedAudioEntries.size} streamed tracks cached temporarily (15-day retention)",
                trailingValue = Formatter.formatFileSize(context, playbackAudioCacheSize),
                actionText = if (playbackAudioCacheSize > 0L || cachedAudioEntries.isNotEmpty()) "Clear" else null,
                onClick = {
                    if (playbackAudioCacheSize > 0L || cachedAudioEntries.isNotEmpty()) {
                        clearTarget = StorageClearTarget.PLAYBACK_CACHE
                    }
                }
            )
            StorageDivider()
            StorageRowItem(
                icon = Icons.Default.Image,
                title = "Artwork & Image Cache",
                subtitle = "Album covers, artist photos and extracted palettes",
                trailingValue = Formatter.formatFileSize(context, totalArtworkAndAppCache),
                actionText = if (totalArtworkAndAppCache > 0L) "Clear" else null,
                onClick = {
                    if (totalArtworkAndAppCache > 0L) {
                        clearTarget = StorageClearTarget.ARTWORK_CACHE
                    }
                }
            )
        }

        Spacer(Modifier.height(22.dp))

        StorageSectionLabel("ARTWORK CACHE LIMIT")
        StorageGroupCard {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Max Cache Limit",
                        fontFamily = Inter,
                        fontWeight = FontWeight.Medium,
                        fontSize = 15.sp,
                        color = GratiaTheme.colors.textPrimary
                    )
                    Text(
                        text = "$cacheLimitMb MB",
                        fontFamily = Inter,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = GratiaTheme.colors.accent
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Limits disk space used for cached artwork without affecting downloaded songs.",
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textSecondary
                )
                Slider(
                    value = cacheLimitMb.toFloat(),
                    onValueChange = { scope.launch { settingsDataStore.setCacheLimitMb(it.toInt()) } },
                    valueRange = 100f..2000f,
                    steps = 18,
                    colors = SliderDefaults.colors(
                        thumbColor = GratiaTheme.colors.accent,
                        activeTrackColor = GratiaTheme.colors.accent,
                        inactiveTrackColor = GratiaTheme.colors.surfaceHover
                    )
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("100 MB", fontFamily = Inter, fontSize = 11.sp, color = GratiaTheme.colors.textSecondary)
                    Text("2 GB", fontFamily = Inter, fontSize = 11.sp, color = GratiaTheme.colors.textSecondary)
                }
            }
        }
    }

    if (clearTarget != StorageClearTarget.NONE) {
        val isPlaybackClear = clearTarget == StorageClearTarget.PLAYBACK_CACHE
        AlertDialog(
            onDismissRequest = { clearTarget = StorageClearTarget.NONE },
            title = {
                Text(
                    text = if (isPlaybackClear) "Clear Playback Cache?" else "Clear Artwork Cache?",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = if (isPlaybackClear) {
                        "Removes temporary streamed audio data. Permanent downloaded songs, local music, playlists, favorites and listening history are never deleted."
                    } else {
                        "Removes cached cover art and color palettes; images re-download when needed. Permanent downloads and local music are never deleted."
                    },
                    fontFamily = Inter
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            if (isPlaybackClear) {
                                PlaybackAudioCache.getInstance(context).clearPlaybackCache()
                            } else {
                                cacheManager.clearArtworkCache()
                                cacheManager.clearCoilCache()
                            }
                            refreshSizes()
                            clearTarget = StorageClearTarget.NONE
                        }
                    }
                ) {
                    Text("Clear", color = GratiaTheme.colors.error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { clearTarget = StorageClearTarget.NONE }) {
                    Text("Cancel", color = GratiaTheme.colors.textSecondary)
                }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
            titleContentColor = GratiaTheme.colors.textPrimary,
            textContentColor = GratiaTheme.colors.textSecondary
        )
    }
}

@Composable
private fun StorageSectionLabel(title: String) {
    Text(
        text = title,
        fontFamily = Inter,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
        color = GratiaTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
    )
}

@Composable
private fun StorageGroupCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(GratiaTheme.colors.surface)
            .border(0.5.dp, GratiaTheme.colors.glassBorder.copy(alpha = 0.6f), RoundedCornerShape(14.dp)),
        content = content
    )
}

@Composable
private fun StorageRowItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingValue: String?,
    actionText: String? = null,
    onClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = GratiaTheme.colors.textSecondary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                color = GratiaTheme.colors.textPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = Inter,
                fontSize = 12.sp,
                color = GratiaTheme.colors.textSecondary,
                lineHeight = 16.sp
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (!trailingValue.isNullOrBlank()) {
                Text(
                    text = trailingValue,
                    fontFamily = Inter,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = GratiaTheme.colors.textPrimary
                )
            }
            if (!actionText.isNullOrBlank()) {
                Text(
                    text = actionText,
                    fontFamily = Inter,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.accent
                )
            } else if (onClick != null) {
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = GratiaTheme.colors.textSecondary.copy(alpha = 0.5f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun StorageDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 50.dp),
        thickness = 0.5.dp,
        color = GratiaTheme.colors.glassBorder.copy(alpha = 0.6f)
    )
}
