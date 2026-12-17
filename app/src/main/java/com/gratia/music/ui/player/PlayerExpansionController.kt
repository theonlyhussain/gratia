/*
 * Adapted from BitChord's PlayerSheetMotion architecture (https://github.com/kushagrasinghx/BitChord),
 * licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Critically damped spring matching BitChord's PlayerSheetMotion:
 * no bounce/overshoot, brisk departure, gentle settle as the artwork lands home.
 */
internal const val PLAYER_SLIDE_STIFFNESS = 195f

/** Sub-pixel threshold to end the spring cleanly without tail stalling. */
internal const val PLAYER_SLIDE_SETTLED_PX = 0.5f

/** How long open() waits for initial layout bounds before starting the spring anyway. */
private const val LAYOUT_WAIT_MS = 300L

/** Interface connecting mini-player drag gestures to the shared host controller. */
interface MiniPlayerPull {
    /** Called synchronously per vertical drag delta (negative = upwards). */
    fun drag(delta: Float)

    /** Called on pointer lift with vertical release velocity in px/s. */
    fun release(velocity: Float)

    /** Called on pointer cancel so interrupted drags settle cleanly. */
    fun cancel()
}

/**
 * Single authoritative motion controller connecting [MiniPlayer] and [ExpandedPlayer].
 *
 * Tracks one continuous vertical offset [offsetPx] in `[0f, travelPx]` where
 * `0f` is fully expanded and `travelPx` is collapsed onto [MiniPlayer].
 * All interrupts, direction reversals, taps, and drags continue smoothly from
 * the current visual position without resetting or jumping.
 */
@Stable
class PlayerExpansionController(
    private val scope: CoroutineScope,
    private val dock: PlayerDock,
    private val isShownState: () -> Boolean,
    private val setShownState: (Boolean) -> Unit,
    private val onTargetOpenChanged: (Boolean) -> Unit = {},
    private val nanoTimeProvider: () -> Long = { System.nanoTime() },
) : MiniPlayerPull {

    /** Current offset below fully open in pixels (`0f` = open, `travelPx` = collapsed). */
    var offsetPx by mutableFloatStateOf(0f)
        internal set

    /** Total vertical travel distance between collapsed and expanded in pixels. */
    var travelPx by mutableFloatStateOf(0f)
        internal set

    /** True once ExpandedPlayer root bounds have laid out. */
    var laidOut by mutableStateOf(false)

    /** True while an active pointer drag owns the sheet offset. */
    var isDragging by mutableStateOf(false)
        private set

    /** True while the sheet is settling toward closed (used to let touches pass through). */
    var isClosing by mutableStateOf(false)
        private set

    /** Mirrors the user's reduced-motion accessibility preference. */
    var reduceMotion by mutableStateOf(false)

    /** Flick velocity threshold in px/s (`400.dp` equivalent). */
    var flingVelocityPxS by mutableFloatStateOf(1000f)

    /** Position distance threshold for collapsing downward slowly (`120.dp` equivalent). */
    var dismissDistancePx by mutableFloatStateOf(360f)

    /** Position distance threshold for expanding upward slowly (`140.dp` equivalent). */
    var expandDistancePx by mutableFloatStateOf(420f)

    /** Minimum vertical travel before a flick velocity counts (`24.dp` equivalent). */
    var minFlickDragPx by mutableFloatStateOf(48f)

    /** Upper bound for clamped release velocity from `ViewConfiguration.maximumFlingVelocity`. */
    var maxFlingVelocityPxS by mutableFloatStateOf(8000f)

    private var hasInitializedTravel = false
    private var startedFromCollapsed = false
    private var targetOpen = isShownState()
    private var pullStartAt = 0f
    private var pullStartNanos = 0L
    private var settleJob: Job? = null

    /** Normalized expansion progress: `0f` collapsed, `1f` expanded. */
    val openFraction: Float
        get() = PlayerDock.computeOpenFraction(offsetPx = offsetPx, travelPx = travelPx)

    /** Updates container height without disrupting in-flight drags or animations. */
    fun syncTravel(newTravelPx: Float, startExpanded: Boolean = false) {
        val safeTravel = newTravelPx.coerceAtLeast(1f)
        val oldTravel = travelPx
        travelPx = safeTravel
        dock.sheetTravel = safeTravel

        if (!hasInitializedTravel) {
            hasInitializedTravel = true
            val initialOpen = startExpanded || isShownState()
            targetOpen = initialOpen
            isClosing = false
            if (initialOpen && !isShownState()) {
                setShownState(true)
            }
            offsetPx = if (initialOpen) 0f else safeTravel
            return
        }

        if (!isShownState() && settleJob?.isActive != true && !isDragging) {
            targetOpen = false
            offsetPx = safeTravel
        } else if (isShownState() && !isClosing && settleJob?.isActive != true && !isDragging) {
            targetOpen = true
            offsetPx = 0f
        } else if (oldTravel > 0f && oldTravel != safeTravel) {
            val fraction = (offsetPx / oldTravel).coerceIn(0f, 1f)
            offsetPx = (fraction * safeTravel).coerceIn(0f, safeTravel)
        } else {
            offsetPx = offsetPx.coerceIn(0f, safeTravel)
        }
    }

    /** Programmatic open (MiniPlayer tap, notification open, or interrupting a close). */
    fun open() {
        val safeTravel = travelPx.coerceAtLeast(1f)
        dock.sheetTravel = safeTravel

        if (isShownState()) {
            // Already open or actively settling open from a release/fling (preserve velocity!).
            if (targetOpen && !isDragging && (settleJob?.isActive == true || (!isClosing && offsetPx <= 0.5f))) {
                return
            }
            // Interrupted mid-close or mid-settle: animate cleanly from current offsetPx back to 0f.
            settleJob?.cancel()
            targetOpen = true
            isClosing = false
            isDragging = false
            onTargetOpenChanged(true)
            val from = offsetPx.coerceIn(0f, safeTravel)
            if (reduceMotion) {
                offsetPx = 0f
                return
            }
            settleJob = scope.launch {
                slide(from = from, to = 0f)
                offsetPx = 0f
            }
            return
        }

        settleJob?.cancel()
        targetOpen = true
        isClosing = false
        isDragging = false
        offsetPx = safeTravel
        laidOut = false
        setShownState(true)
        onTargetOpenChanged(true)

        if (reduceMotion) {
            offsetPx = 0f
            return
        }

        settleJob = scope.launch {
            withTimeoutOrNull(LAYOUT_WAIT_MS) { snapshotFlow { laidOut }.first { it } }
            val startFrom = offsetPx.coerceIn(0f, travelPx.coerceAtLeast(1f))
            slide(from = startFrom, to = 0f)
            offsetPx = 0f
        }
    }

    /** Programmatic close (back button, navigating out of player, interrupting an open). */
    fun close() {
        if (!isShownState() || isClosing) return
        val safeTravel = travelPx.coerceAtLeast(1f)
        settleJob?.cancel()
        targetOpen = false
        isClosing = true
        isDragging = false
        onTargetOpenChanged(false)

        val from = offsetPx.coerceIn(0f, safeTravel)
        if (reduceMotion) {
            finishDismiss()
            return
        }

        settleJob = scope.launch {
            slide(from = from, to = safeTravel)
            finishDismiss()
        }
    }

    /** Resets cleanly if currentSong clears to null. */
    fun resetClosed() {
        settleJob?.cancel()
        targetOpen = false
        isClosing = false
        isDragging = false
        laidOut = false
        offsetPx = travelPx.coerceAtLeast(0f)
        if (isShownState()) {
            setShownState(false)
        }
    }

    /** Begins an interactive collapse or re-grab drag from [ExpandedPlayer]. */
    fun startExpandedDrag() {
        if (!isShownState()) return
        settleJob?.cancel()
        isClosing = false
        startedFromCollapsed = false
        isDragging = true
        pullStartAt = offsetPx
        pullStartNanos = nanoTimeProvider()
    }

    /** Continues an interactive vertical drag on [ExpandedPlayer]. */
    fun dragExpanded(delta: Float) {
        if (!isShownState()) return
        if (!isDragging) {
            startExpandedDrag()
        }
        val safeTravel = travelPx.coerceAtLeast(1f)
        offsetPx = (offsetPx + delta).coerceIn(0f, safeTravel)
    }

    /** Pulls the sheet from [MiniPlayer] (or catches an in-flight settle mid-air). */
    override fun drag(delta: Float) {
        val safeTravel = travelPx.coerceAtLeast(1f)
        dock.sheetTravel = safeTravel

        if (!isShownState()) {
            if (delta >= 0f) return
            settleJob?.cancel()
            isClosing = false
            startedFromCollapsed = true
            isDragging = true
            offsetPx = safeTravel
            pullStartAt = safeTravel
            pullStartNanos = nanoTimeProvider()
            laidOut = false
            setShownState(true)
        } else if (!isDragging) {
            settleJob?.cancel()
            isClosing = false
            startedFromCollapsed = false
            isDragging = true
            pullStartAt = offsetPx
            pullStartNanos = nanoTimeProvider()
        }

        offsetPx = (offsetPx + delta).coerceIn(0f, safeTravel)
    }

    override fun release(velocity: Float) {
        if (!isShownState() && !isDragging) return
        val safeTravel = travelPx.coerceAtLeast(1f)
        val wasCollapsedStart = startedFromCollapsed
        isDragging = false

        val effectiveVelocity = computeEffectiveVelocity(
            reportedVelocityPxS = velocity,
            currentOffsetPx = offsetPx,
            pullStartOffsetPx = pullStartAt,
            elapsedNanos = nanoTimeProvider() - pullStartNanos,
            maxFlingVelocityPxS = maxFlingVelocityPxS,
        )

        val shouldOpen = decideOpenOnRelease(
            offsetPx = offsetPx,
            travelPx = safeTravel,
            startedFromCollapsed = wasCollapsedStart,
            velocityPxS = effectiveVelocity,
            flingVelocityPxS = flingVelocityPxS,
            dismissDistancePx = dismissDistancePx,
            expandDistancePx = expandDistancePx,
            minFlickDragPx = minFlickDragPx,
        )

        settleTo(open = shouldOpen, velocity = effectiveVelocity)
    }

    override fun cancel() {
        if (!isShownState() && !isDragging) return
        val wasCollapsedStart = startedFromCollapsed
        isDragging = false
        val safeTravel = travelPx.coerceAtLeast(1f)
        val shouldOpen = decideOpenOnRelease(
            offsetPx = offsetPx,
            travelPx = safeTravel,
            startedFromCollapsed = wasCollapsedStart,
            velocityPxS = 0f,
            flingVelocityPxS = flingVelocityPxS,
            dismissDistancePx = dismissDistancePx,
            expandDistancePx = expandDistancePx,
            minFlickDragPx = minFlickDragPx,
        )
        settleTo(open = shouldOpen, velocity = 0f)
    }

    private fun settleTo(open: Boolean, velocity: Float) {
        val safeTravel = travelPx.coerceAtLeast(1f)
        settleJob?.cancel()
        targetOpen = open
        isClosing = !open
        onTargetOpenChanged(open)

        val from = offsetPx.coerceIn(0f, safeTravel)
        val target = if (open) 0f else safeTravel

        if (reduceMotion) {
            if (open) {
                offsetPx = 0f
                isClosing = false
            } else {
                finishDismiss()
            }
            return
        }

        settleJob = scope.launch {
            if (open && !laidOut) {
                withTimeoutOrNull(LAYOUT_WAIT_MS) { snapshotFlow { laidOut }.first { it } }
            }
            slide(from = from, to = target, velocity = velocity)
            if (open) {
                offsetPx = 0f
                isClosing = false
            } else {
                finishDismiss()
            }
        }
    }

    private suspend fun slide(from: Float, to: Float, velocity: Float = 0f) {
        val safeTravel = travelPx.coerceAtLeast(1f)
        animate(
            initialValue = from.coerceIn(0f, safeTravel),
            targetValue = to.coerceIn(0f, safeTravel),
            initialVelocity = velocity,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = PLAYER_SLIDE_STIFFNESS,
                visibilityThreshold = PLAYER_SLIDE_SETTLED_PX,
            ),
        ) { value, _ ->
            offsetPx = value.coerceIn(0f, safeTravel)
        }
    }

    private fun finishDismiss() {
        isClosing = false
        isDragging = false
        laidOut = false
        offsetPx = travelPx.coerceAtLeast(0f)
        setShownState(false)
    }

    companion object {
        /**
         * Combines instant pointer release velocity with average pull speed so fast flicks
         * with a zero-velocity final frame still settle as flicks, while respecting explicit
         * mid-drag direction reversals.
         */
        internal fun computeEffectiveVelocity(
            reportedVelocityPxS: Float,
            currentOffsetPx: Float,
            pullStartOffsetPx: Float,
            elapsedNanos: Long,
            maxFlingVelocityPxS: Float,
        ): Float {
            val clampedRelease = reportedVelocityPxS.coerceIn(-maxFlingVelocityPxS, maxFlingVelocityPxS)
            val seconds = elapsedNanos / 1e9f
            val average = if (seconds > 0.005f) {
                ((currentOffsetPx - pullStartOffsetPx) / seconds).coerceIn(-maxFlingVelocityPxS, maxFlingVelocityPxS)
            } else {
                0f
            }
            // If user reversed direction cleanly right before releasing, honor final velocity direction.
            if (clampedRelease != 0f && average * clampedRelease < 0f && abs(clampedRelease) > 150f) {
                return clampedRelease
            }
            return if (abs(average) > abs(clampedRelease)) average else clampedRelease
        }

        /**
         * Pure target-state decision on gesture release.
         *
         * Negative [velocityPxS] is upward (towards expanded); positive is downward (towards collapsed).
         */
        internal fun decideOpenOnRelease(
            offsetPx: Float,
            travelPx: Float,
            startedFromCollapsed: Boolean,
            velocityPxS: Float,
            flingVelocityPxS: Float,
            dismissDistancePx: Float,
            expandDistancePx: Float,
            minFlickDragPx: Float = 24f,
        ): Boolean {
            val travel = travelPx.coerceAtLeast(1f)
            val clampedOffset = offsetPx.coerceIn(0f, travel)
            val draggedUp = (travel - clampedOffset).coerceAtLeast(0f)
            val isUpwardFlick = velocityPxS <= -flingVelocityPxS
            val isDownwardFlick = velocityPxS >= flingVelocityPxS

            return if (startedFromCollapsed) {
                val slowOpenThreshold = minOf(travel * 0.5f, expandDistancePx)
                when {
                    isUpwardFlick && draggedUp >= minFlickDragPx -> true
                    isDownwardFlick -> false
                    else -> draggedUp >= slowOpenThreshold
                }
            } else {
                val slowCloseThreshold = minOf(travel * 0.5f, dismissDistancePx)
                when {
                    isUpwardFlick -> true
                    isDownwardFlick && clampedOffset >= minFlickDragPx -> false
                    clampedOffset >= slowCloseThreshold -> false
                    else -> true
                }
            }
        }
    }
}
