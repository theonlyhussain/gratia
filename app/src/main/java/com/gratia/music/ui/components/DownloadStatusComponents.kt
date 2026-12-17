package com.gratia.music.ui.components

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.hasRemoteIdentity
import com.gratia.music.download.DownloadBatchSummary
import com.gratia.music.download.DownloadItemEntry
import com.gratia.music.download.DownloadState
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk

/**
 * Resolves the effective [DownloadState] for [song] from the live ledger.
 */
fun effectiveDownloadState(
    song: SongEntity,
    downloadStates: Map<String, DownloadState>,
    downloadKeyProvider: (SongEntity) -> String,
): DownloadState {
    if (!song.hasRemoteIdentity()) return DownloadState.NotDownloaded
    if (song.isDownloaded) return DownloadState.Downloaded
    return downloadStates[downloadKeyProvider(song)] ?: DownloadState.NotDownloaded
}

/**
 * Compact circular download affordance & live progress indicator shown beside songs on Home.
 *
 * - [DownloadState.NotDownloaded]: clean download action icon.
 * - [DownloadState.Resolving] or [DownloadState.Downloading] with `progress == null`:
 *   indeterminate circular indicator (truthful when total size is unknown).
 * - [DownloadState.Downloading] with non-null `progress`: determinate circular indicator
 *   driven by actual bytes downloaded / total bytes.
 * - [DownloadState.Downloaded]: clean completed checkmark.
 * - [DownloadState.Failed]: retry / error icon.
 */
@Composable
fun SongDownloadIndicator(
    songTitle: String,
    downloadState: DownloadState,
    onDownload: () -> Unit,
    onInspectProgress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (downloadState) {
        is DownloadState.NotDownloaded -> {
            Box(
                modifier = modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDownload)
                    .semantics { contentDescription = "Download $songTitle" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.ArrowCircleDown,
                    contentDescription = null,
                    tint = GratiaTheme.colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        is DownloadState.Resolving -> {
            Box(
                modifier = modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onInspectProgress)
                    .semantics { contentDescription = "Preparing download for $songTitle" },
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = GratiaTheme.colors.accent,
                    trackColor = GratiaTheme.colors.surfaceHover,
                )
            }
        }
        is DownloadState.Downloading -> {
            val pctText = downloadState.progress?.let { "${(it * 100f).toInt().coerceIn(0, 100)}%" }
            Box(
                modifier = modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onInspectProgress)
                    .semantics {
                        contentDescription = if (pctText != null) {
                            "Downloading $songTitle $pctText"
                        } else {
                            "Downloading $songTitle"
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val p = downloadState.progress
                if (p != null) {
                    CircularProgressIndicator(
                        progress = { p.coerceIn(0f, 1f) },
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                }
            }
        }
        is DownloadState.Downloaded -> {
            Box(
                modifier = modifier
                    .size(30.dp)
                    .semantics { contentDescription = "$songTitle downloaded" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = GratiaTheme.colors.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        is DownloadState.Failed -> {
            Box(
                modifier = modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onInspectProgress)
                    .semantics { contentDescription = "Retry download for $songTitle" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = GratiaTheme.colors.error,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Conditional top-bar download indicator positioned beside the Profile avatar on Home.
 *
 * Appears ONLY while downloads are active/queued or have unacknowledged results,
 * displays a real circular progress ring driven by total transferred bytes, and hides
 * cleanly once all active downloads finish and are acknowledged.
 */
@Composable
fun TopBarDownloadButton(
    summary: DownloadBatchSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = summary.shouldShowIndicator,
        enter = fadeIn() + scaleIn(initialScale = 0.8f),
        exit = fadeOut() + scaleOut(targetScale = 0.8f),
        modifier = modifier,
    ) {
        val hasFailedOnly = !summary.hasActiveDownloads && summary.unacknowledgedFailedCount > 0
        val description = when {
            summary.hasActiveDownloads -> {
                val pct = summary.overallProgress?.let { " ${(it * 100f).toInt().coerceIn(0, 100)}%" }.orEmpty()
                "Downloads (${summary.activeCount} active$pct)"
            }
            hasFailedOnly -> "Downloads (${summary.unacknowledgedFailedCount} failed)"
            else -> "Downloads (${summary.unacknowledgedCompletedCount} completed)"
        }

        Box(
            modifier = Modifier
                .size(36.dp)
                .then(
                    if (LocalLiquidGlassState.current.isActive) {
                        Modifier.liquidGlassChrome(
                            shape = CircleShape,
                            preset = GlassPreset.HEADER_CONTROL,
                            useBackdropCapture = false,
                        )
                    } else {
                        Modifier
                            .clip(CircleShape)
                            .background(GratiaTheme.colors.surface)
                    }
                )
                .bounceClick(onClick = onClick)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            when {
                summary.hasActiveDownloads -> {
                    val progress = summary.overallProgress
                    if (progress != null) {
                        CircularProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(34.dp),
                            strokeWidth = 2.2.dp,
                            color = GratiaTheme.colors.accent,
                            trackColor = GratiaTheme.colors.surfaceHover,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(34.dp),
                            strokeWidth = 2.2.dp,
                            color = GratiaTheme.colors.accent,
                            trackColor = GratiaTheme.colors.surfaceHover,
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ArrowDownward,
                        contentDescription = null,
                        tint = GratiaTheme.colors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                hasFailedOnly -> {
                    CircularProgressIndicator(
                        progress = { 1f },
                        modifier = Modifier.size(34.dp),
                        strokeWidth = 2.dp,
                        color = GratiaTheme.colors.error,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = GratiaTheme.colors.error,
                        modifier = Modifier.size(16.dp),
                    )
                }
                else -> {
                    CircularProgressIndicator(
                        progress = { 1f },
                        modifier = Modifier.size(34.dp),
                        strokeWidth = 2.dp,
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = GratiaTheme.colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * Interactive batch Download Manager sheet opened from [TopBarDownloadButton].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadManagerSheet(
    items: List<DownloadItemEntry>,
    summary: DownloadBatchSummary,
    onCancelItem: (key: String) -> Unit,
    onRetryItem: (key: String) -> Unit,
    onCancelAll: () -> Unit,
    onRetryAllFailed: () -> Unit,
    onClearFinished: () -> Unit,
    onAcknowledge: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        onAcknowledge()
    }

    ModalBottomSheet(
        onDismissRequest = {
            onAcknowledge()
            onDismiss()
        },
        containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        contentColor = GratiaTheme.colors.textPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Downloads",
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                        color = GratiaTheme.colors.textPrimary,
                    )
                    val subtitle = buildBatchSubtitle(context, summary)
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            fontFamily = Inter,
                            fontSize = 12.sp,
                            color = GratiaTheme.colors.textSecondary,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (summary.failedCount > 0) {
                        TextButton(onClick = onRetryAllFailed) {
                            Text("Retry Failed", color = GratiaTheme.colors.accent, fontSize = 12.sp)
                        }
                    }
                    if (summary.hasActiveDownloads) {
                        TextButton(onClick = onCancelAll) {
                            Text("Cancel All", color = GratiaTheme.colors.error, fontSize = 12.sp)
                        }
                    } else if (items.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                onClearFinished()
                                onDismiss()
                            },
                        ) {
                            Text("Clear", color = GratiaTheme.colors.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }

            if (summary.hasActiveDownloads) {
                Spacer(Modifier.height(10.dp))
                val batchProgress = summary.overallProgress
                if (batchProgress != null) {
                    LinearProgressIndicator(
                        progress = { batchProgress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No active downloads",
                        fontFamily = Inter,
                        fontSize = 14.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(items, key = { it.key }) { item ->
                        DownloadManagerItemRow(
                            item = item,
                            onCancel = { onCancelItem(item.key) },
                            onRetry = { onRetryItem(item.key) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadManagerItemRow(
    item: DownloadItemEntry,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(GratiaTheme.colors.background.copy(alpha = 0.55f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArtImage(
            coverArtPath = item.artworkUrl,
            title = item.title,
            artist = item.artist,
            size = 44.dp,
            cornerRadius = 8.dp,
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                fontFamily = Inter,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = GratiaTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.artist.isNotBlank()) {
                Text(
                    text = item.artist,
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(4.dp))

            when (val st = item.state) {
                is DownloadState.Resolving -> {
                    Text(
                        text = "Preparing audio stream…",
                        fontFamily = Inter,
                        fontSize = 11.sp,
                        color = GratiaTheme.colors.accent,
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                }
                is DownloadState.Downloading -> {
                    val doneFmt = Formatter.formatShortFileSize(context, st.bytesDownloaded)
                    val totFmt = st.totalBytes?.let { Formatter.formatShortFileSize(context, it) }
                    val pct = st.progress?.let { "${(it * 100f).toInt().coerceIn(0, 100)}%" }
                    val line = when {
                        pct != null && totFmt != null -> "$pct · $doneFmt / $totFmt"
                        totFmt != null -> "$doneFmt / $totFmt"
                        st.bytesDownloaded > 0L -> doneFmt
                        else -> "Downloading…"
                    }
                    Text(
                        text = line,
                        fontFamily = Inter,
                        fontSize = 11.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                    Spacer(Modifier.height(4.dp))
                    if (st.progress != null) {
                        LinearProgressIndicator(
                            progress = { st.progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = GratiaTheme.colors.accent,
                            trackColor = GratiaTheme.colors.surfaceHover,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = GratiaTheme.colors.accent,
                            trackColor = GratiaTheme.colors.surfaceHover,
                        )
                    }
                }
                is DownloadState.Downloaded -> {
                    Text(
                        text = "Saved for offline playback",
                        fontFamily = Inter,
                        fontSize = 11.sp,
                        color = GratiaTheme.colors.accent,
                    )
                }
                is DownloadState.Failed -> {
                    Text(
                        text = st.message,
                        fontFamily = Inter,
                        fontSize = 11.sp,
                        color = GratiaTheme.colors.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                is DownloadState.NotDownloaded -> Unit
            }
        }

        Spacer(Modifier.width(8.dp))

        when (item.state) {
            is DownloadState.Resolving, is DownloadState.Downloading -> {
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cancel ${item.title}",
                        tint = GratiaTheme.colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            is DownloadState.Failed -> {
                IconButton(
                    onClick = onRetry,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Retry ${item.title}",
                        tint = GratiaTheme.colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            is DownloadState.Downloaded -> {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Downloaded",
                    tint = GratiaTheme.colors.accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            is DownloadState.NotDownloaded -> Unit
        }
    }
}

private fun buildBatchSubtitle(
    context: android.content.Context,
    summary: DownloadBatchSummary,
): String {
    val parts = mutableListOf<String>()
    if (summary.activeCount > 0) {
        parts += "${summary.activeCount} active"
        val exp = summary.totalBytesExpected
        if (exp != null && exp > 0L) {
            val doneFmt = Formatter.formatShortFileSize(context, summary.totalBytesDownloaded)
            val expFmt = Formatter.formatShortFileSize(context, exp)
            parts += "$doneFmt / $expFmt"
        } else if (summary.totalBytesDownloaded > 0L) {
            parts += Formatter.formatShortFileSize(context, summary.totalBytesDownloaded)
        }
    } else {
        if (summary.unacknowledgedCompletedCount > 0) {
            parts += "${summary.unacknowledgedCompletedCount} completed"
        }
        if (summary.failedCount > 0) {
            parts += "${summary.failedCount} failed"
        }
    }
    return parts.joinToString(" · ")
}


/**
 * Interactive download-status bottom sheet opened when tapping the progress indicator
 * beside a track on Home.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadStatusSheet(
    song: SongEntity,
    downloadState: DownloadState,
    onCancelDownload: () -> Unit,
    onRetryDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        contentColor = GratiaTheme.colors.textPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = song.title,
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = GratiaTheme.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (song.artist.isNotBlank()) {
                Text(
                    text = song.artist,
                    fontFamily = Inter,
                    fontSize = 13.sp,
                    color = GratiaTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(4.dp))

            when (downloadState) {
                is DownloadState.Resolving -> {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = GratiaTheme.colors.accent,
                        trackColor = GratiaTheme.colors.surfaceHover,
                    )
                    Text(
                        text = "Preparing audio stream…",
                        fontFamily = Inter,
                        fontSize = 13.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
                is DownloadState.Downloading -> {
                    val progress = downloadState.progress
                    val totalBytes = downloadState.totalBytes
                    val doneFmt = Formatter.formatFileSize(context, downloadState.bytesDownloaded)
                    val totalFmt = totalBytes?.let { Formatter.formatFileSize(context, it) }

                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            color = GratiaTheme.colors.accent,
                            trackColor = GratiaTheme.colors.surfaceHover,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            color = GratiaTheme.colors.accent,
                            trackColor = GratiaTheme.colors.surfaceHover,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (totalFmt != null) "$doneFmt / $totalFmt" else "$doneFmt downloaded",
                            fontFamily = Inter,
                            fontSize = 13.sp,
                            color = GratiaTheme.colors.textPrimary,
                        )
                        if (progress != null) {
                            Text(
                                text = "${(progress * 100f).toInt().coerceIn(0, 100)}%",
                                fontFamily = SpaceGrotesk,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = GratiaTheme.colors.accent,
                            )
                        }
                    }
                }
                is DownloadState.Downloaded -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = GratiaTheme.colors.accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Downloaded and ready for offline playback",
                            fontFamily = Inter,
                            fontSize = 14.sp,
                            color = GratiaTheme.colors.textPrimary,
                        )
                    }
                }
                is DownloadState.Failed -> {
                    Text(
                        text = downloadState.message,
                        fontFamily = Inter,
                        fontSize = 13.sp,
                        color = GratiaTheme.colors.error,
                    )
                }
                is DownloadState.NotDownloaded -> {
                    Text(
                        text = "Not downloaded",
                        fontFamily = Inter,
                        fontSize = 13.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (downloadState) {
                    is DownloadState.Resolving, is DownloadState.Downloading -> {
                        OutlinedButton(
                            onClick = {
                                onCancelDownload()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = GratiaTheme.colors.error),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancel Download")
                        }
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GratiaTheme.colors.surfaceHover,
                                contentColor = GratiaTheme.colors.textPrimary,
                            ),
                        ) {
                            Text("Close")
                        }
                    }
                    is DownloadState.Failed -> {
                        Button(
                            onClick = {
                                onRetryDownload()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = GratiaTheme.colors.accent),
                        ) {
                            Text("Retry Download")
                        }
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Dismiss")
                        }
                    }
                    else -> {
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = GratiaTheme.colors.accent),
                        ) {
                            Text("Done")
                        }
                    }
                }
            }
        }
    }
}

