/*
 * Gesture pull & dock registration adapted from BitChord (https://github.com/kushagrasinghx/BitChord),
 * licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.CoverColorCache
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.ui.components.GlassSurface
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.MarqueeText
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

private const val MINI_PULL_BIAS = 1.0f
private val MINI_PULL_LIFT_EASE = 72.dp
private const val MINI_PULL_LIFT_RATE = 0.5f

internal fun miniPullLift(pulled: Float, ease: Float): Float =
    if (pulled <= 0f || ease <= 0f) {
        0f
    } else {
        MINI_PULL_LIFT_RATE * 2f * ease * (sqrt(1f + pulled / ease) - 1f)
    }

/**
 * Centralized gesture arbitrator for [MiniPlayer]:
 * - Claims upward vertical pulls (where vertical movement is dominant) and drives [pull]
 *   plus a rubber-band pill lift read only at draw time.
 * - Leaves horizontal swipes unconsumed until horizontal slop is met so [HorizontalPager] owns
 *   left/right track switching cleanly, then consumes residual edge/single-song drags.
 * - Consumes downward drags past slop without dismissing or clearing the queue so underlying lists
 *   behind [MiniPlayer] never scroll on stray swipes.
 * - Leaves taps inside touchSlop untouched for [miniPlayerTapOnly] and child buttons.
 */
@Composable
internal fun Modifier.miniPlayerGestures(
    pull: MiniPlayerPull?,
    onPullStartPrefetch: () -> Unit = {},
): Modifier {
    val currentPull by rememberUpdatedState(pull)
    val currentPrefetch by rememberUpdatedState(onPullStartPrefetch)
    val scope = rememberCoroutineScope()
    val lift = remember { mutableFloatStateOf(0f) }
    val settle = remember { arrayOfNulls<Job>(1) }

    return pointerInput(Unit) {
        val liftEase = MINI_PULL_LIFT_EASE.toPx()
        val slop = viewConfiguration.touchSlop
        val maxVelocity = viewConfiguration.maximumFlingVelocity
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointer = down.id
            var start: PointerInputChange? = null

            while (start == null) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer }
                    ?: return@awaitEachGesture
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                val moved = change.position - down.position

                // Wait per-axis so a slight diagonal move doesn't steal horizontal slop from HorizontalPager.
                val upwardSlop = moved.y < 0f && -moved.y >= slop && abs(moved.x) < -moved.y * MINI_PULL_BIAS
                val downwardSlop = moved.y > 0f && moved.y >= slop && abs(moved.x) <= moved.y
                val horizontalSlop = abs(moved.x) >= slop

                if (upwardSlop) {
                    if (currentPull == null) return@awaitEachGesture
                    change.consume()
                    start = change
                } else if (downwardSlop || horizontalSlop) {
                    // HorizontalPager runs on the child first; reaching here unconsumed means
                    // downward swipe or edge/single-song horizontal swipe -> consume cleanly.
                    change.consume()
                    drag(pointer) { residual ->
                        if (!residual.isConsumed) residual.consume()
                    }
                    return@awaitEachGesture
                }
            }

            val slopped = start ?: return@awaitEachGesture
            val target = currentPull ?: return@awaitEachGesture
            settle[0]?.cancel()
            currentPrefetch()

            val tracker = VelocityTracker()
            tracker.addPointerInputChange(down)
            tracker.addPointerInputChange(slopped)

            val initialDelta = slopped.position.y - down.position.y
            target.drag(initialDelta)
            var pulled = (-initialDelta).coerceAtLeast(0f)
            lift.floatValue = miniPullLift(pulled, liftEase)

            val finished = drag(pointer) { change ->
                val delta = change.positionChange().y
                change.consume()
                tracker.addPointerInputChange(change)
                pulled = (pulled - delta).coerceAtLeast(0f)
                target.drag(delta)
                lift.floatValue = miniPullLift(pulled, liftEase)
            }

            if (finished) {
                val velocity = tracker.calculateVelocity().y.coerceIn(-maxVelocity, maxVelocity)
                target.release(velocity)
            } else {
                target.cancel()
            }

            val from = lift.floatValue
            settle[0] = scope.launch {
                animate(
                    initialValue = from,
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = 0.65f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                ) { value, _ -> lift.floatValue = value }
            }
        }
    }.graphicsLayer { translationY = -lift.floatValue }
}

/**
 * Slop-safe tap modifier for [MiniPlayer]'s row: expands only on genuine taps within touch slop
 * (when child buttons have not consumed the press), never firing during horizontal pager swipes
 * or vertical drags.
 */
@Composable
internal fun Modifier.miniPlayerTapOnly(
    onTap: () -> Unit,
): Modifier {
    val currentOnTap by rememberUpdatedState(onTap)
    return semantics {
        onClick(label = "Expand player") {
            currentOnTap()
            true
        }
    }.pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed) return@awaitEachGesture
            val pointer = down.id
            var upChange: PointerInputChange? = null

            while (upChange == null) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer }
                    ?: return@awaitEachGesture
                if (change.isConsumed) return@awaitEachGesture
                if ((change.position - down.position).getDistance() >= slop) {
                    return@awaitEachGesture
                }
                if (!change.pressed) {
                    upChange = change
                }
            }

            val release = upChange ?: return@awaitEachGesture
            if (!release.isConsumed) {
                release.consume()
                currentOnTap()
            }
        }
    }
}

/**
 * Redesigned mini player that feels connected to the full expanded player.
 *
 * Design details:
 * - Glass surface container matching the Gratia aesthetic
 * - Album art thumbnail (44dp) with GDL medium corners
 * - Song title + artist with crossfade on song change
 * - Thin progress line across the bottom edge
 * - Play/Pause + Next buttons
 * - Tapping expands to full player
 * - Color-tinted subtle background from cover art
 */
@Composable
fun MiniPlayer(
    playerViewModel: PlayerViewModel,
    modifier: Modifier = Modifier,
    pull: MiniPlayerPull? = null,
    onExpand: () -> Unit = { playerViewModel.expandPlayer() },
) {
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val queue by playerViewModel.queue.collectAsState()
    // A tapped remote track is a request in flight until the stream is proven:
    // the bar shows resolving instead of pretending the old position applies.
    val isResolvingRemote by playerViewModel.isResolvingRemote.collectAsState()
    val loadState by playerViewModel.playerManager.loadState.collectAsState()
    val isTrackLoading = loadState == com.gratia.music.player.PlayerManager.PlaybackLoadState.RESOLVING ||
        loadState == com.gratia.music.player.PlayerManager.PlaybackLoadState.BUFFERING ||
        isResolvingRemote

    val song = currentSong ?: return
    val androidContext = androidx.compose.ui.platform.LocalContext.current
    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(androidContext) }
    val reduceAnimation by settingsDataStore.reduceAnimationFlow.collectAsState(initial = false)
    val dock = LocalPlayerDock.current

    val sleepTimerActive by playerViewModel.sleepTimerActive.collectAsState()
    val sleepTimerRemainingMs by playerViewModel.sleepTimerRemainingMs.collectAsState()

    val view = LocalView.current
    val haptics = GratiaTheme.haptics
    val motion = GratiaTheme.motion

    // Extract cover colors for subtle tinting
    var coverColors by remember { mutableStateOf(CoverColorCache.FALLBACK) }
    LaunchedEffect(song.id, song.coverArtPath, song.artworkUrl) {
        coverColors = CoverColorCache.getColors(song.id, song.coverArtPath ?: song.artworkUrl)
    }

    val initialPage = remember(queue, song.id) {
        val idx = playerViewModel.playerManager.currentQueueIndex
        if (idx in queue.indices && queue[idx].id == song.id) idx
        else {
            val findIdx = queue.indexOfFirst { it.id == song.id }
            if (findIdx != -1) findIdx else 0
        }
    }
    
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = initialPage,
        pageCount = { queue.size.coerceAtLeast(1) }
    )

    val isMiniDragged by pagerState.interactionSource.collectIsDraggedAsState()
    var miniUserInitiatedSwipe by remember { mutableStateOf(false) }

    LaunchedEffect(isMiniDragged) {
        if (isMiniDragged) {
            miniUserInitiatedSwipe = true
        }
    }

    // Sync pager with current song when it changes externally
    val currentQueueIndex by playerViewModel.currentQueueIndex.collectAsState()
    var lastSyncedQueueHash by remember { mutableIntStateOf(System.identityHashCode(queue)) }
    LaunchedEffect(song.id, currentQueueIndex, queue) {
        val queueChanged = System.identityHashCode(queue) != lastSyncedQueueHash
        lastSyncedQueueHash = System.identityHashCode(queue)
        val target = if (currentQueueIndex in queue.indices && queue[currentQueueIndex].id == song.id) {
            currentQueueIndex
        } else {
            queue.indexOfFirst { it.id == song.id }
        }
        if (target != -1 && target != pagerState.currentPage && target in queue.indices && !isMiniDragged) {
            miniUserInitiatedSwipe = false
            if (queueChanged || abs(target - pagerState.currentPage) > 2) {
                pagerState.scrollToPage(target)
            } else {
                pagerState.animateScrollToPage(target)
            }
        }
    }

    // Play song ONLY when user commits a manual swipe gesture and settles on another page
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress to pagerState.settledPage }
            .collect { (scrolling, settled) ->
                if (!scrolling && miniUserInitiatedSwipe) {
                    miniUserInitiatedSwipe = false
                    val targetSong = queue.getOrNull(settled)
                    if (targetSong != null && (targetSong.id != currentSong?.id || settled != currentQueueIndex)) {
                        haptics.light(view)
                        playerViewModel.playFromQueue(settled)
                    }
                }
            }
    }

    val nextSkipMotion = rememberPlayerSkipMotion(active = true, reduceMotion = reduceAnimation)
    val glassState = LocalLiquidGlassState.current
    val pillContainerModifier = modifier
        .fillMaxWidth()
        .padding(horizontal = GratiaTheme.spacing.mediumLarge, vertical = GratiaTheme.spacing.small)
        .miniPlayerGestures(
            pull = pull,
            onPullStartPrefetch = {
                val active = currentSong
                if (active != null) {
                    com.gratia.music.ui.components.ArtworkPrefetcher.prefetchExpanded(
                        androidContext,
                        active.coverArtPath ?: active.artworkUrl,
                        fallbackUrl = active.artworkUrl,
                        coverSource = active.coverSource,
                    )
                }
            },
        )

    val pagerContent: @Composable () -> Unit = {
        androidx.compose.foundation.pager.HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 0.dp),
            userScrollEnabled = queue.size > 1,
            beyondViewportPageCount = if (queue.size > 1) 1 else 0
        ) { page ->
            val pageSong = queue.getOrNull(page) ?: return@HorizontalPager
        var pageCoverColors by remember { mutableStateOf(CoverColorCache.FALLBACK) }
        LaunchedEffect(pageSong.id, pageSong.coverArtPath, pageSong.artworkUrl) {
            pageCoverColors = CoverColorCache.getColors(pageSong.id, pageSong.coverArtPath ?: pageSong.artworkUrl)
        }
        Column {
            // Main content row
            val androidContext = androidx.compose.ui.platform.LocalContext.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .miniPlayerTapOnly {
                        com.gratia.music.ui.components.ArtworkPrefetcher.prefetchExpanded(
                            androidContext,
                            pageSong.coverArtPath ?: pageSong.artworkUrl,
                            fallbackUrl = pageSong.artworkUrl,
                            coverSource = pageSong.coverSource,
                        )
                        onExpand()
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Album art with playing indicator overlay and PlayerDock coordinate reporting
                val isCurrentTrack = pageSong.id == currentSong?.id
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.playerDockArt(
                        dock = dock,
                        isCurrentTrack = isCurrentTrack,
                        corner = 8.dp,
                    )
                ) {
                    CoverArtImage(
                        coverArtPath = pageSong.coverArtPath,
                        fallbackUrl = pageSong.artworkUrl,
                        coverSource = pageSong.coverSource,
                        title = pageSong.title,
                        artist = pageSong.artist,
                        size = 44.dp,
                        cornerRadius = 8.dp, // Rounded square
                        fontSize = 12.sp
                    )
                    
                    // Semi-transparent overlay when playing
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isPlaying && pageSong.id == currentSong?.id,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Box(
                            modifier = Modifier
                                .size(GratiaTheme.spacing.heroSmall)
                                .background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            com.gratia.music.ui.components.PlayingIndicator(
                                isPaused = false,
                                color = Color.White
                            )
                        }
                    }
                }

                Spacer(Modifier.width(GratiaTheme.spacing.mediumSmall))

                // Title + Artist (marquee runs only on the active stationary page so adjacent
                // pages neither overlap ghost text nor tick off-screen marquee loops)
                Column(modifier = Modifier.weight(1f)) {
                    val titleStyle = GratiaTheme.typography.body.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
                    )
                    if (isCurrentTrack && isPlaying && !pagerState.isScrollInProgress && !reduceAnimation) {
                        MarqueeText(
                            text = pageSong.title,
                            style = titleStyle,
                            color = GratiaTheme.colors.textPrimary,
                        )
                    } else {
                        GratiaText(
                            text = pageSong.title,
                            style = titleStyle,
                            color = GratiaTheme.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GratiaText(
                        text = pageSong.artist,
                        style = GratiaTheme.typography.caption,
                        color = GratiaTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Play/Pause - Redesigned Circular Button
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(GratiaTheme.colors.textPrimary.copy(alpha = 0.05f), androidx.compose.foundation.shape.CircleShape)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = androidx.compose.foundation.LocalIndication.current,
                            onClick = {
                                haptics.light(view)
                                playerViewModel.togglePlay()
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    // The shared control: same rounded glyph, same crossfade
                    // and same loading behaviour the expanded player uses, so
                    // the icon no longer changes shape when the player expands
                    // and loading is judged identically on both surfaces.
                    PlayPauseControl(
                        isPlaying = isPlaying,
                        isLoading = isTrackLoading && pageSong.id == currentSong?.id,
                        size = 24.dp,
                        tint = GratiaTheme.colors.textPrimary,
                        reduceMotion = reduceAnimation,
                    )
                }

                // Sleep Timer Countdown
                androidx.compose.animation.AnimatedVisibility(
                    visible = sleepTimerActive,
                    enter = fadeIn() + androidx.compose.animation.expandHorizontally(),
                    exit = fadeOut() + androidx.compose.animation.shrinkHorizontally()
                ) {
                    val totalSeconds = sleepTimerRemainingMs / 1000
                    val minutes = totalSeconds / 60
                    val seconds = totalSeconds % 60
                    val timeString = String.format("%d:%02d", minutes, seconds)

                    Row(
                        modifier = Modifier
                            .padding(start = GratiaTheme.spacing.small)
                            .background(GratiaTheme.colors.surfaceHover, RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = androidx.compose.material.icons.Icons.Outlined.Bedtime,
                            contentDescription = "Sleep Timer",
                            modifier = Modifier.size(12.dp),
                            tint = GratiaTheme.colors.accent
                        )
                        Spacer(Modifier.width(4.dp))
                        com.gratia.music.ui.components.GratiaText(
                            text = timeString,
                            style = GratiaTheme.typography.caption.copy(
                                fontFamily = com.gratia.music.ui.theme.JetBrainsMono,
                                fontSize = 10.sp,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
                            ),
                            color = GratiaTheme.colors.accent
                        )
                    }
                }

                // Next
                Box(
                    modifier = Modifier
                        .padding(start = GratiaTheme.spacing.small)
                        .size(32.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .clickable {
                            haptics.light(view)
                            nextSkipMotion.onTap()
                            playerViewModel.nextSong()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerSkipGlyph(
                        motion = nextSkipMotion,
                        vector = Icons.Rounded.FastForward,
                        contentDescription = "Next",
                        tint = GratiaTheme.colors.textSecondary,
                        modifier = Modifier.size(GratiaTheme.icons.small),
                        previous = false,
                    )
                }
            }

            MiniPlayerProgressLine(
                playerViewModel = playerViewModel,
                isResolving = isResolvingRemote && pageSong.id == currentSong?.id,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .padding(horizontal = 14.dp)
            )
        }
    }
    }

    if (glassState.isActive) {
        Box(
            modifier = pillContainerModifier.liquidGlassChrome(
                shape = androidx.compose.foundation.shape.CircleShape,
                preset = GlassPreset.MINI_PLAYER,
                tintColor = coverColors.dominant.copy(alpha = if (glassState.isDark) 0.14f else 0.10f),
                backdropOverride = glassState.appBackdrop,
            ),
            contentAlignment = Alignment.Center,
        ) {
            pagerContent()
        }
    } else {
        GlassSurface(
            modifier = pillContainerModifier,
            shape = androidx.compose.foundation.shape.CircleShape,
            backgroundColor = GratiaTheme.colors.surface.copy(alpha = 1f),
            glowColor = coverColors.dominant,
            elevation = 12.dp,
            borderColorStart = if (GratiaTheme.colors.isDark) {
                Color.White.copy(alpha = 0.1f)
            } else {
                Color.Black.copy(alpha = 0.05f)
            },
            borderColorEnd = Color.Transparent,
            content = { pagerContent() },
        )
    }
}

@Composable
private fun MiniPlayerProgressLine(
    playerViewModel: PlayerViewModel,
    isResolving: Boolean,
    modifier: Modifier = Modifier
) {
    val accentColor = GratiaTheme.colors.accent
    val progressTrackColor = GratiaTheme.colors.progressTrack

    if (isResolving) {
        androidx.compose.material3.LinearProgressIndicator(
            modifier = modifier,
            color = accentColor,
            trackColor = Color.Transparent
        )
    } else {
        val currentTimeMs by playerViewModel.currentTimeMs.collectAsState()
        val durationMs by playerViewModel.durationMs.collectAsState()
        val progress by remember {
            derivedStateOf {
                if (durationMs > 0) (currentTimeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
            }
        }

        Canvas(modifier = modifier) {
            val trackHeight = size.height
            val cornerR = trackHeight / 2f

            drawRoundRect(
                color = progressTrackColor,
                topLeft = Offset.Zero,
                size = Size(size.width, trackHeight),
                cornerRadius = CornerRadius(cornerR, cornerR)
            )

            val activeWidth = size.width * progress
            if (activeWidth > 0f) {
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset.Zero,
                    size = Size(activeWidth, trackHeight),
                    cornerRadius = CornerRadius(cornerR, cornerR)
                )
            }
        }
    }
}

/** Utility: format milliseconds as m:ss */
fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSecs = ms / 1000
    val mins = totalSecs / 60
    val secs = totalSecs % 60
    return "$mins:${secs.toString().padStart(2, '0')}"
}

/** Utility: get initials from a title string */
fun getInitials(title: String): String {
    return title.split(" ").filter { it.isNotBlank() }.take(2).map { it.first().uppercase() }.joinToString("")
}
