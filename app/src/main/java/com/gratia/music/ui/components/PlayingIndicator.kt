package com.gratia.music.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.gratia.music.ui.theme.GratiaTheme

private val EaseInOut = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

/**
 * Single authoritative predicate deciding whether a song row is active or
 * actively animating its playing indicator. Ensures downloaded, cached, or
 * offline tracks never display active playback indicators unless their stable
 * ID matches the player's current track.
 */
object PlaybackIndicatorState {
    fun isCurrentTrack(songId: String?, currentSongId: String?): Boolean =
        !songId.isNullOrBlank() && !currentSongId.isNullOrBlank() && songId == currentSongId

    fun isActivelyPlaying(songId: String?, currentSongId: String?, isPlaying: Boolean): Boolean =
        isCurrentTrack(songId, currentSongId) && isPlaying
}

/**
 * Animated playing bars (equalizer animation). When [isPaused] is true,
 * draws static non-animating bars so a paused track stays identifiable without motion.
 */
@Composable
fun PlayingIndicator(
    modifier: Modifier = Modifier,
    color: Color = GratiaTheme.colors.accent,
    isPaused: Boolean = false
) {
    val isTabActive = com.gratia.music.ui.LocalIsTabActive.current
    if (isPaused || !isTabActive) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = modifier
                .height(14.dp)
                .semantics { contentDescription = "Paused" }
        ) {
            listOf(6.dp, 11.dp, 8.dp).forEach { barHeight ->
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(barHeight)
                        .clip(RoundedCornerShape(1.dp))
                        .background(color.copy(alpha = 0.72f))
                )
            }
        }
        return
    }

    val infiniteTransition = rememberInfiniteTransition(label = "playingBars")

    val bar1Height by infiniteTransition.animateFloat(
        initialValue = 4f,
        targetValue = 14f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = EaseInOut),
            repeatMode = RepeatMode.Reverse
        ), label = "bar1"
    )
    val bar2Height by infiniteTransition.animateFloat(
        initialValue = 8f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = EaseInOut, delayMillis = 150),
            repeatMode = RepeatMode.Reverse
        ), label = "bar2"
    )
    val bar3Height by infiniteTransition.animateFloat(
        initialValue = 6f,
        targetValue = 12f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = EaseInOut, delayMillis = 300),
            repeatMode = RepeatMode.Reverse
        ), label = "bar3"
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = modifier
            .height(14.dp)
            .semantics { contentDescription = "Playing" }
    ) {
        listOf(bar1Height, bar2Height, bar3Height).forEach { height ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(height.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(color)
            )
        }
    }
}
