/*
 * Adapted from BitChord's PlayerDock architecture (https://github.com/kushagrasinghx/BitChord),
 * licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp as lerpRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.toSize

/**
 * Coordinates continuous screen-space artwork docking between [MiniPlayer] and
 * [ExpandedPlayer] without tearing down or reloading the underlying artwork.
 */
@Stable
class PlayerDock {
    private var miniArt by mutableStateOf<LayoutCoordinates?>(null)
    private var miniArtCorner: Dp = 8.dp

    /**
     * Current vertical sheet offset in pixels (0f when fully expanded, [sheetTravel] when collapsed).
     */
    var sheetOffset: (() -> Float)? by mutableStateOf(null)

    /** Total vertical travel distance of the player sheet in pixels. */
    var sheetTravel by mutableFloatStateOf(0f)

    /** Whether the current ExpandedPlayer mode participates in artwork docking. */
    var attached by mutableStateOf(false)

    /** True once ExpandedPlayer has measured the active destination artwork rect. */
    var targetReady by mutableStateOf(false)

    /** Called by MiniPlayer's cover thumbnail on placement. */
    fun reportMiniArt(coordinates: LayoutCoordinates, corner: Dp = 8.dp) {
        if (miniArt !== coordinates) miniArt = coordinates
        miniArtCorner = corner
    }

    /** Called when the MiniPlayer thumbnail leaves composition so stale bounds are dropped. */
    fun releaseMiniArt(coordinates: LayoutCoordinates) {
        if (miniArt === coordinates) miniArt = null
    }

    fun hasMiniArt(): Boolean = miniArt?.isAttached == true

    fun miniArtOnScreen(): Rect? {
        val coordinates = miniArt?.takeIf { it.isAttached } ?: return null
        val size = coordinates.size.toSize()
        if (size.width <= 0f || size.height <= 0f) return null
        val topLeft = runCatching { coordinates.localToScreen(Offset.Zero) }.getOrNull() ?: return null
        val bottomRight = runCatching {
            coordinates.localToScreen(Offset(size.width, size.height))
        }.getOrNull() ?: return null
        return Rect(topLeft, bottomRight)
    }

    fun miniArtCorner(): Dp = miniArtCorner

    fun offset(): Float? = sheetOffset?.invoke()?.takeUnless { it.isNaN() }

    /**
     * 1f when fully expanded, 0f when sitting on MiniPlayer.
     */
    fun openFraction(): Float {
        val travel = sheetTravel
        val offset = offset() ?: return 0f
        if (travel <= 0f) return 0f
        return computeOpenFraction(offsetPx = offset, travelPx = travel)
    }

    // Read all snapshot inputs unconditionally inside derivedStateOf so short-circuit
    // evaluation never drops subscriptions on initial unplaced frames.
    private val coversMiniArtState = derivedStateOf {
        val isAttached = attached
        val hasMini = hasMiniArt()
        val hasTarget = targetReady
        val open = openFraction()
        isAttached && hasMini && hasTarget && open > 0f
    }

    /** True while the expanding/collapsing hero artwork owns the cover image. */
    val coversMiniArt: Boolean
        get() = coversMiniArtState.value

    companion object {
        fun computeOpenFraction(offsetPx: Float, travelPx: Float): Float {
            if (travelPx <= 0f || offsetPx.isNaN()) return 0f
            return (1f - offsetPx / travelPx).coerceIn(0f, 1f)
        }

        fun interpolateArtworkRect(
            miniRect: Rect?,
            openRect: Rect,
            openFraction: Float,
        ): Rect {
            if (miniRect == null) return openRect
            return lerpRect(miniRect, openRect, openFraction.coerceIn(0f, 1f))
        }

        fun interpolateCorner(
            miniCorner: Dp,
            openCorner: Dp,
            openFraction: Float,
        ): Dp = lerp(miniCorner, openCorner, openFraction.coerceIn(0f, 1f))
    }
}

/**
 * Registers a mini-player cover thumbnail with [PlayerDock] and hides it in place
 * while the expanding/collapsing portal artwork covers it.
 */
@Composable
internal fun Modifier.playerDockArt(
    dock: PlayerDock?,
    isCurrentTrack: Boolean,
    corner: Dp = 8.dp,
): Modifier {
    if (dock == null) return this
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(dock, isCurrentTrack) {
        onDispose {
            placed[0]?.let(dock::releaseMiniArt)
            placed[0] = null
        }
    }
    return this
        .onGloballyPositioned { coordinates ->
            if (isCurrentTrack) {
                placed[0] = coordinates
                dock.reportMiniArt(coordinates, corner)
            } else {
                placed[0]?.let(dock::releaseMiniArt)
                placed[0] = null
            }
        }
        .graphicsLayer {
            alpha = if (dock.coversMiniArt && isCurrentTrack) 0f else 1f
        }
}

val LocalPlayerDock = staticCompositionLocalOf<PlayerDock?> { null }
