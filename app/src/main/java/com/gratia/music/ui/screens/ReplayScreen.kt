package com.gratia.music.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.TrackListenSummary
import com.gratia.music.data.repository.StatsRepository
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.LocalSnackbarHostState
import com.gratia.music.ui.components.AppleSectionHeader
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.ui.components.EmptyStateView
import com.gratia.music.ui.components.formatListeningDuration
import com.gratia.music.ui.components.pluralLabel
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/**
 * Time ranges supported by Listening Stats. All boundaries are computed in the
 * device's local timezone via [StatsRepository.boundsFor].
 */
enum class ReplayPeriod(val label: String, val activityPeriod: StatsRepository.ActivityPeriod) {
    TODAY("Today", StatsRepository.ActivityPeriod.TODAY),
    WEEK("This Week", StatsRepository.ActivityPeriod.WEEK),
    MONTH("This Month", StatsRepository.ActivityPeriod.MONTH),
    YEAR("This Year", StatsRepository.ActivityPeriod.YEAR),
    ALL("All Time", StatsRepository.ActivityPeriod.ALL);

    fun bounds(): Pair<Long, Long> = StatsRepository.boundsFor(activityPeriod)
}

/**
 * Listening Stats dashboard showing truthful Overview metrics, real non-interpolated
 * Listening Activity chart, Top Songs/Artists/Albums/Genres, local-timezone filters,
 * and atomic Clear Listening History.
 */
@Composable
fun ReplayScreen(
    playerViewModel: PlayerViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToAlbum: (String) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = LocalSnackbarHostState.current
    var period by remember { mutableStateOf(ReplayPeriod.WEEK) }
    var summary by remember { mutableStateOf<StatsRepository.StatsSummary?>(null) }
    var topSongRow by remember { mutableStateOf<SongRowData?>(null) }
    var songsById by remember { mutableStateOf<Map<String, SongEntity>>(emptyMap()) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val songRepo = remember { com.gratia.music.data.repository.SongRepository(GratiaApp.instance.database.songDao()) }
    val statsVersion by remember { StatsRepository.observeStatsVersion() }.collectAsState(initial = 0L)
    val isPlaying by playerViewModel.isPlaying.collectAsState()

    LaunchedEffect(period, statsVersion, isPlaying) {
        val (start, end) = period.bounds()
        val s = StatsRepository.summary(start, end, period.activityPeriod)
        summary = s
        val ids = s.topSongs.map { it.songId }.toSet()
        songsById = withContext(Dispatchers.IO) {
            ids.associateWith { songRepo.getSongById(it) }.filterValues { it != null }.mapValues { it.value!! }
        }
        topSongRow = s.topSongs.firstOrNull()?.let { t ->
            SongRowData(
                TrackListenSummary(t.songId, t.title, t.artist, t.totalSeconds, t.artworkUrl, t.plays),
                songsById[t.songId],
            )
        }
    }

    val headerPeriod = when (period) {
        ReplayPeriod.TODAY -> java.time.LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
        ReplayPeriod.WEEK -> "Week of ${java.time.LocalDate.now().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).format(java.time.format.DateTimeFormatter.ofPattern("MMMM d"))}"
        ReplayPeriod.MONTH -> "${java.time.LocalDate.now().month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${java.time.Year.now().value}"
        ReplayPeriod.YEAR -> "${java.time.Year.now().value}"
        ReplayPeriod.ALL -> "All recorded history"
    }

    val heroArt = topSongRow?.song?.let { it.coverArtPath ?: it.artworkUrl }
        ?: topSongRow?.track?.artworkUrl
    val hasHistory = (summary?.totalSeconds ?: 0L) > 0L

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
    ) {
        if (hasHistory && heroArt != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to GratiaTheme.colors.accent.copy(alpha = 0.14f),
                            1f to GratiaTheme.colors.background,
                        )
                    )
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                bottom = 48.dp + com.gratia.music.ui.LocalBottomPadding.current
            )
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = GratiaTheme.colors.textPrimary,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Listening Stats",
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            color = GratiaTheme.colors.textPrimary,
                        )
                        Text(
                            text = headerPeriod,
                            fontFamily = Inter,
                            fontSize = 13.sp,
                            color = GratiaTheme.colors.textSecondary,
                        )
                    }
                    IconButton(onClick = { showClearConfirm = true }) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = "Clear listening history",
                            tint = GratiaTheme.colors.textSecondary,
                        )
                    }
                }
            }

            // Period filter chips
            item(key = "period_filters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReplayPeriod.entries.forEach { p ->
                        val selected = p == period
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = if (selected) GratiaTheme.colors.accent else GratiaTheme.colors.surface,
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { period = p },
                        ) {
                            Text(
                                text = p.label,
                                fontFamily = Inter,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp,
                                color = if (selected) Color.Black else GratiaTheme.colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            val s = summary
            if (s == null) {
                item { Box(Modifier.height(220.dp)) }
            } else if (s.totalSeconds == 0L && s.playCount == 0L) {
                item(key = "empty_stats") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyStateView(
                            icon = Icons.Rounded.Insights,
                            headline = "No Listening History",
                            description = "Play songs to see real listening time, activity charts, and top tracks for ${period.label.lowercase(Locale.getDefault())}.",
                        )
                    }
                }
            } else {
                // ── Overview Section ──────────────────────────────────────
                item(key = "overview") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Overview",
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp,
                            color = GratiaTheme.colors.textPrimary,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OverviewMetricCard(
                                label = "Listening Time",
                                value = formatListeningDuration(s.totalSeconds),
                                modifier = Modifier.weight(1.15f),
                                emphasized = true,
                            )
                            OverviewMetricCard(
                                label = "Total Plays",
                                value = s.playCount.toString(),
                                modifier = Modifier.weight(0.92f),
                            )
                            OverviewMetricCard(
                                label = "Unique Songs",
                                value = s.distinctSongs.toString(),
                                modifier = Modifier.weight(0.92f),
                            )
                        }

                        // Highlight cards for Most-Played Song & Most-Played Artist
                        val topSong = s.topSongs.firstOrNull()
                        val topArtist = s.topArtists.firstOrNull()
                        if (topSong != null || topArtist != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (topSong != null) {
                                    HighlightLeaderCard(
                                        eyebrow = "MOST-PLAYED SONG",
                                        title = topSong.title,
                                        subtitle = "${topSong.artist} · ${formatListeningDuration(topSong.totalSeconds)}",
                                        artwork = songsById[topSong.songId]?.coverArtPath ?: topSong.artworkUrl,
                                        circular = false,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (topArtist != null) {
                                    HighlightLeaderCard(
                                        eyebrow = "MOST-PLAYED ARTIST",
                                        title = topArtist.name,
                                        subtitle = "${pluralLabel(topArtist.plays.toInt(), "play", "plays")} · ${formatListeningDuration(topArtist.totalSeconds)}",
                                        artwork = topArtist.artworkUrl,
                                        circular = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                // ── Listening Activity Chart ──────────────────────────────
                if (s.activityBuckets.any { it.listenedSeconds > 0L }) {
                    item(key = "activity_chart") {
                        Spacer(Modifier.height(16.dp))
                        ListeningActivityChartCard(
                            buckets = s.activityBuckets,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                }

                // ── Top Songs ────────────────────────────────────────────
                if (s.topSongs.isNotEmpty()) {
                    item(key = "top_songs_hdr") {
                        Spacer(Modifier.height(22.dp))
                        AppleSectionHeader(title = "Top Songs")
                    }
                    val topSongs = s.topSongs.take(10)
                    items(topSongs.size, key = { "song_${topSongs[it].songId}" }) { i ->
                        val t = topSongs[i]
                        ReplayRankRow(
                            rank = i + 1,
                            title = t.title,
                            subtitle = t.artist,
                            trailingTop = formatListeningDuration(t.totalSeconds),
                            trailingBottom = if (t.plays > 0) pluralLabel(t.plays.toInt(), "play", "plays") else null,
                            coverArtPath = songsById[t.songId]?.coverArtPath ?: t.artworkUrl,
                        )
                    }
                }

                // ── Top Artists ──────────────────────────────────────────
                if (s.topArtists.isNotEmpty()) {
                    item(key = "top_artists_hdr") {
                        Spacer(Modifier.height(20.dp))
                        AppleSectionHeader(title = "Top Artists")
                    }
                    val topArtists = s.topArtists.take(10)
                    items(topArtists.size, key = { "artist_${topArtists[it].name}" }) { i ->
                        val a = topArtists[i]
                        ReplayRankRow(
                            rank = i + 1,
                            title = a.name,
                            subtitle = if (a.plays > 0) pluralLabel(a.plays.toInt(), "play", "plays") else null,
                            trailingTop = formatListeningDuration(a.totalSeconds),
                            trailingBottom = null,
                            coverArtPath = a.artworkUrl,
                            circularArtwork = true,
                        )
                    }
                }

                // ── Top Albums ───────────────────────────────────────────
                if (s.topAlbums.isNotEmpty()) {
                    item(key = "top_albums_hdr") {
                        Spacer(Modifier.height(20.dp))
                        AppleSectionHeader(title = "Top Albums")
                    }
                    val topAlbums = s.topAlbums.take(10)
                    items(topAlbums.size, key = { "album_${topAlbums[it].name}" }) { i ->
                        val al = topAlbums[i]
                        ReplayRankRow(
                            rank = i + 1,
                            title = al.name,
                            subtitle = al.artist,
                            trailingTop = formatListeningDuration(al.totalSeconds),
                            trailingBottom = if (al.plays > 0) pluralLabel(al.plays.toInt(), "play", "plays") else null,
                            coverArtPath = al.artworkUrl,
                        )
                    }
                }

                // ── Top Genres (only real metadata) ──────────────────────
                if (s.topGenres.isNotEmpty()) {
                    item(key = "top_genres_hdr") {
                        Spacer(Modifier.height(20.dp))
                        AppleSectionHeader(title = "Top Genres")
                    }
                    val topGenres = s.topGenres
                    items(topGenres.size, key = { "genre_${topGenres[it].name}" }) { i ->
                        val g = topGenres[i]
                        ReplayRankRow(
                            rank = i + 1,
                            title = g.name,
                            subtitle = null,
                            trailingTop = formatListeningDuration(g.totalSeconds),
                            trailingBottom = null,
                            coverArtPath = null,
                        )
                    }
                }

                // ── Peak insight ─────────────────────────────────────────
                val patternLine = buildString {
                    s.peakHour?.let { h ->
                        append("Peak listening window: ${hourLabel(h)}.")
                        s.biggestDay?.let { d ->
                            append(" Highest day: ${prettyDayWithYear(d.dateString)}.")
                        }
                    }
                }
                if (patternLine.isNotBlank()) {
                    item(key = "pattern_insight") {
                        Spacer(Modifier.height(22.dp))
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = GratiaTheme.colors.surface,
                        ) {
                            Text(
                                text = patternLine,
                                fontFamily = Inter,
                                fontSize = 13.sp,
                                color = GratiaTheme.colors.textSecondary,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = {
                Text(
                    "Clear Listening History?",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    color = GratiaTheme.colors.textPrimary,
                )
            },
            text = {
                Text(
                    "This permanently clears all listening statistics and playback history. Your songs, downloaded files, playback cache, playlists, favorites, lyrics, and artwork will stay safe.",
                    fontFamily = Inter,
                    color = GratiaTheme.colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        scope.launch {
                            StatsRepository.clearListeningHistory()
                            val (start, end) = period.bounds()
                            summary = StatsRepository.summary(start, end, period.activityPeriod)
                            topSongRow = null
                            songsById = emptyMap()
                            snackbarHostState.showSnackbar("Listening history cleared")
                        }
                    },
                ) {
                    Text("Clear History", color = GratiaTheme.colors.error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Cancel", color = GratiaTheme.colors.textSecondary)
                }
            },
            containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        )
    }
}

@Composable
private fun OverviewMetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = GratiaTheme.colors.surface,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = value,
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = if (emphasized) 22.sp else 20.sp,
                color = if (emphasized) GratiaTheme.colors.accent else GratiaTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                fontFamily = Inter,
                fontSize = 11.sp,
                color = GratiaTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HighlightLeaderCard(
    eyebrow: String,
    title: String,
    subtitle: String,
    artwork: String?,
    circular: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = GratiaTheme.colors.surface,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CoverArtImage(
                coverArtPath = artwork,
                fallbackUrl = artwork,
                title = title,
                artist = subtitle,
                size = 44.dp,
                cornerRadius = if (circular) 22.dp else 8.dp,
                fontSize = 13.sp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = eyebrow,
                    fontFamily = Inter,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 9.sp,
                    letterSpacing = 0.8.sp,
                    color = GratiaTheme.colors.accent,
                    maxLines = 1,
                )
                Text(
                    text = title,
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = GratiaTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    fontFamily = Inter,
                    fontSize = 11.sp,
                    color = GratiaTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ListeningActivityChartCard(
    buckets: List<StatsRepository.ActivityBucket>,
    modifier: Modifier = Modifier,
) {
    val maxSeconds = remember(buckets) {
        buckets.maxOfOrNull { it.listenedSeconds }?.coerceAtLeast(1L) ?: 1L
    }
    val peak = remember(buckets) {
        buckets.maxByOrNull { it.listenedSeconds }?.takeIf { it.listenedSeconds > 0L }
    }
    val accent = GratiaTheme.colors.accent
    val trackBg = GratiaTheme.colors.surfaceHover

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = GratiaTheme.colors.surface,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Listening Activity",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = GratiaTheme.colors.textPrimary,
                )
                if (peak != null) {
                    Text(
                        text = "Peak: ${peak.label} · ${formatListeningDuration(peak.listenedSeconds)}",
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
            ) {
                val count = buckets.size.coerceAtLeast(1)
                val slotWidth = size.width / count.toFloat()
                val gap = (slotWidth * 0.28f).coerceAtMost(8.dp.toPx())
                val barWidth = (slotWidth - gap).coerceAtLeast(2.dp.toPx())
                val maxBarHeight = size.height

                // Baseline
                drawLine(
                    color = trackBg,
                    start = Offset(0f, maxBarHeight - 1f),
                    end = Offset(size.width, maxBarHeight - 1f),
                    strokeWidth = 1.dp.toPx(),
                )

                buckets.forEachIndexed { idx, bucket ->
                    val fraction = (bucket.listenedSeconds.toFloat() / maxSeconds.toFloat()).coerceIn(0f, 1f)
                    val x = idx * slotWidth + (slotWidth - barWidth) / 2f
                    if (bucket.listenedSeconds > 0L) {
                        val barHeight = (maxBarHeight * fraction).coerceAtLeast(4.dp.toPx())
                        val isPeak = peak != null && bucket.label == peak.label && bucket.listenedSeconds == peak.listenedSeconds
                        drawRoundRect(
                            color = if (isPeak) accent else accent.copy(alpha = 0.65f),
                            topLeft = Offset(x, maxBarHeight - barHeight),
                            size = Size(barWidth, barHeight),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    } else {
                        drawRoundRect(
                            color = trackBg.copy(alpha = 0.45f),
                            topLeft = Offset(x, maxBarHeight - 2.dp.toPx()),
                            size = Size(barWidth, 2.dp.toPx()),
                            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val labeled = buckets.filter { it.axisLabel.isNotBlank() }
                labeled.forEach { b ->
                    Text(
                        text = b.axisLabel,
                        fontFamily = Inter,
                        fontSize = 10.sp,
                        color = GratiaTheme.colors.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReplayRankRow(
    rank: Int,
    title: String,
    subtitle: String?,
    trailingTop: String,
    trailingBottom: String?,
    coverArtPath: String?,
    circularArtwork: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            fontFamily = SpaceGrotesk,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = if (rank <= 3) GratiaTheme.colors.accent else GratiaTheme.colors.textSecondary,
            modifier = Modifier.width(26.dp),
        )
        CoverArtImage(
            coverArtPath = coverArtPath,
            fallbackUrl = coverArtPath,
            title = title,
            artist = subtitle.orEmpty(),
            size = 46.dp,
            cornerRadius = if (circularArtwork) 23.dp else 8.dp,
            fontSize = 14.sp,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = GratiaTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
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
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = trailingTop,
                fontFamily = Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                color = GratiaTheme.colors.textPrimary,
            )
            if (!trailingBottom.isNullOrBlank()) {
                Text(
                    text = trailingBottom,
                    fontFamily = Inter,
                    fontSize = 11.sp,
                    color = GratiaTheme.colors.textSecondary,
                )
            }
        }
    }
}

private data class SongRowData(
    val track: TrackListenSummary,
    val song: SongEntity?,
)

private fun hourLabel(hour: Int): String {
    val h = ((hour % 24) + 24) % 24
    return when {
        h == 0 -> "midnight"
        h < 12 -> "$h AM"
        h == 12 -> "noon"
        else -> "${h - 12} PM"
    }
}

private fun prettyDayWithYear(dateString: String): String = runCatching {
    val d = java.time.LocalDate.parse(dateString)
    "${d.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${d.dayOfMonth}, ${d.year}"
}.getOrDefault(dateString)
