package com.gratia.music.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.player.PlayerManager
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.components.ArtworkPrefetcher
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.components.MarqueeText
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

private val ACCESSORY_ART_SIZE = 30.4.dp
private val ACCESSORY_ART_CORNER = 5.7.dp
private val ACCESSORY_LIFT_EASE = 72.dp
private val HORIZONTAL_SKIP_THRESHOLD = 48.dp

/**
 * Compact or expanded now-playing pill docked into the folding liquid glass navigation bar.
 * Preserves [PlayerDock] artwork coordinate reporting across both inline and expanded states,
 * vertical pull-to-expand, horizontal track skipping, and loading-cancellation taps.
 */
@Composable
fun GlassNowPlaying(
    playerViewModel: PlayerViewModel,
    isInline: Boolean,
    contentColor: Color,
    pull: MiniPlayerPull?,
    onExpand: () -> Unit,
    animationsActive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val song by playerViewModel.currentSong.collectAsState()
    val currentSong = song ?: return
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val isResolvingRemote by playerViewModel.isResolvingRemote.collectAsState()
    val loadState by playerViewModel.playerManager.loadState.collectAsState()
    val isTrackLoading = loadState == PlayerManager.PlaybackLoadState.RESOLVING ||
        loadState == PlayerManager.PlaybackLoadState.BUFFERING ||
        isResolvingRemote

    val context = LocalContext.current
    val glassState = LocalLiquidGlassState.current
    val reduceMotion = glassState.reduceMotion
    val dock = LocalPlayerDock.current
    val view = LocalView.current
    val haptics = GratiaTheme.haptics

    val nextMotion = rememberPlayerSkipMotion(
        active = animationsActive,
        reduceMotion = reduceMotion,
    )

    val titleStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = 13.sp,
        fontWeight = FontWeight.W700,
        letterSpacing = 0.15.sp,
    )
    val artistStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 12.sp,
        letterSpacing = 0.35.sp,
    )
    val glyphSlot = if (isInline) 32.dp else 40.dp
    val glyphSize = if (isInline) 24.dp else 29.dp

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .testTag("glass_mini_player")
            .glassNowPlayingGestures(
                pull = pull,
                reduceMotion = reduceMotion,
                onPullStartPrefetch = {
                    ArtworkPrefetcher.prefetchExpanded(
                        context = context,
                        coverArtPath = currentSong.coverArtPath ?: currentSong.artworkUrl,
                        fallbackUrl = currentSong.artworkUrl,
                        coverSource = currentSong.coverSource,
                    )
                },
                onNext = {
                    haptics.light(view)
                    nextMotion.onTap()
                    playerViewModel.nextSong()
                },
                onPrevious = {
                    haptics.light(view)
                    playerViewModel.prevSong()
                },
            )
            .then(modifier)
            .miniPlayerTapOnly(onTap = onExpand),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 16.dp,
                    end = if (isInline) 8.dp else 12.dp,
                    top = 4.dp,
                    bottom = 4.dp,
                ),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(ACCESSORY_ART_SIZE)
                    .playerDockArt(
                        dock = dock,
                        isCurrentTrack = true,
                        corner = ACCESSORY_ART_CORNER,
                    )
                    .clip(RoundedCornerShape(ACCESSORY_ART_CORNER))
                    .background(contentColor.copy(alpha = 0.10f)),
            ) {
                CoverArtImage(
                    coverArtPath = currentSong.coverArtPath,
                    fallbackUrl = currentSong.artworkUrl,
                    coverSource = currentSong.coverSource,
                    title = currentSong.title,
                    artist = currentSong.artist,
                    size = ACCESSORY_ART_SIZE,
                    cornerRadius = ACCESSORY_ART_CORNER,
                    fontSize = 10.sp,
                )
            }

            Spacer(Modifier.width(if (isInline) 8.dp else 9.dp))

            Column(Modifier.weight(1f)) {
                val secondary = contentColor.copy(alpha = 0.70f)
                if (isPlaying && !reduceMotion && animationsActive) {
                    MarqueeText(
                        text = currentSong.title,
                        style = titleStyle,
                        color = contentColor,
                    )
                } else {
                    GratiaText(
                        text = currentSong.title,
                        style = titleStyle,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                GratiaText(
                    text = currentSong.artist,
                    style = artistStyle,
                    color = secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(
                onClick = {
                    haptics.light(view)
                    playerViewModel.togglePlay()
                },
                modifier = Modifier.size(glyphSlot),
            ) {
                PlayPauseControl(
                    isPlaying = isPlaying,
                    isLoading = isTrackLoading,
                    size = glyphSize,
                    tint = contentColor,
                    reduceMotion = reduceMotion,
                )
            }

            if (!isInline) {
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        haptics.light(view)
                        nextMotion.onTap()
                        playerViewModel.nextSong()
                    },
                    modifier = Modifier.size(glyphSlot),
                ) {
                    PlayerSkipGlyph(
                        motion = nextMotion,
                        vector = Icons.Rounded.FastForward,
                        contentDescription = "Next",
                        tint = contentColor,
                        modifier = Modifier.size(20.dp),
                        previous = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun Modifier.glassNowPlayingGestures(
    pull: MiniPlayerPull?,
    reduceMotion: Boolean = false,
    onPullStartPrefetch: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
): Modifier {
    val currentPull by rememberUpdatedState(pull)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentPrefetch by rememberUpdatedState(onPullStartPrefetch)
    val currentOnNext by rememberUpdatedState(onNext)
    val currentOnPrevious by rememberUpdatedState(onPrevious)
    val scope = rememberCoroutineScope()
    val lift = remember { mutableFloatStateOf(0f) }
    val settleJob = remember { arrayOfNulls<Job>(1) }

    return pointerInput(Unit) {
        val liftEasePx = ACCESSORY_LIFT_EASE.toPx()
        val horizontalSkipPx = HORIZONTAL_SKIP_THRESHOLD.toPx()
        val slop = viewConfiguration.touchSlop
        val maxVelocity = viewConfiguration.maximumFlingVelocity

        awaitEachGesture {
            // Observe in Initial pass so directional swipes starting anywhere on the pill
            // (artwork, title/artist, empty background, or near/over buttons) cleanly claim
            // the gesture once touch slop is crossed, while taps inside slop pass untouched.
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val pointer = down.id
            var mode = 0 // 0=undecided, 1=verticalPullUp, 2=verticalSwallowDown, 3=horizontalSkip
            var slopped: PointerInputChange? = null
            var totalDx = 0f

            while (mode == 0) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == pointer }
                    ?: return@awaitEachGesture
                if (!change.pressed || change.changedToUpIgnoreConsumed()) {
                    return@awaitEachGesture
                }
                if (change.isConsumed) return@awaitEachGesture

                val moved = change.position - down.position
                val upwardSlop = moved.y < 0f && -moved.y >= slop && abs(moved.x) <= -moved.y * 1.15f
                val downwardSlop = moved.y > 0f && moved.y >= slop && abs(moved.x) <= moved.y
                val horizontalSlop = abs(moved.x) >= slop

                when {
                    upwardSlop -> {
                        if (currentPull == null) return@awaitEachGesture
                        change.consume()
                        slopped = change
                        mode = 1
                    }
                    downwardSlop -> {
                        change.consume()
                        slopped = change
                        mode = 2
                    }
                    horizontalSlop -> {
                        change.consume()
                        totalDx = moved.x
                        slopped = change
                        mode = 3
                    }
                }
            }

            if (mode == 2 || mode == 3) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == pointer } ?: break
                    if (!change.pressed || change.changedToUpIgnoreConsumed()) {
                        change.consume()
                        if (mode == 3) {
                            totalDx += change.positionChange().x
                            if (totalDx <= -horizontalSkipPx) {
                                currentOnNext()
                            } else if (totalDx >= horizontalSkipPx) {
                                currentOnPrevious()
                            }
                        }
                        break
                    }
                    if (mode == 3) {
                        totalDx += change.positionChange().x
                    }
                    change.consume()
                }
                return@awaitEachGesture
            }

            val startChange = slopped ?: return@awaitEachGesture
            val target = currentPull ?: return@awaitEachGesture
            settleJob[0]?.cancel()
            currentPrefetch()

            val velocityTracker = VelocityTracker()
            velocityTracker.addPointerInputChange(down)
            velocityTracker.addPointerInputChange(startChange)

            val initialDelta = startChange.position.y - down.position.y
            target.drag(initialDelta)
            var pulled = (-initialDelta).coerceAtLeast(0f)
            lift.floatValue = -miniPullLift(pulled, liftEasePx)

            var finishedNormally = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == pointer } ?: break
                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                    change.consume()
                    finishedNormally = true
                    break
                }
                val dy = change.positionChange().y
                change.consume()
                velocityTracker.addPointerInputChange(change)
                pulled = (pulled - dy).coerceAtLeast(0f)
                target.drag(dy)
                lift.floatValue = -miniPullLift(pulled, liftEasePx)
            }

            if (finishedNormally) {
                val vy = velocityTracker.calculateVelocity().y.coerceIn(-maxVelocity, maxVelocity)
                target.release(vy)
            } else {
                target.cancel()
            }

            val startLift = lift.floatValue
            if (currentReduceMotion || startLift == 0f) {
                lift.floatValue = 0f
            } else {
                settleJob[0] = scope.launch {
                    val anim = Animatable(startLift)
                    anim.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = 0.65f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ) {
                        lift.floatValue = value
                    }
                }
            }
        }
    }.graphicsLayer {
        translationY = lift.floatValue
    }
}
