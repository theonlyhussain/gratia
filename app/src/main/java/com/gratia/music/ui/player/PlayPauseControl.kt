package com.gratia.music.ui.player

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared play/pause glyph across MiniPlayer and ExpandedPlayer, driven by
 * contour morphing and spring pinch pulse while preserving accessibility and reduce-motion.
 */
@Composable
fun PlayPauseControl(
    isPlaying: Boolean,
    isLoading: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color,
    reduceMotion: Boolean = false,
    enablePressCircle: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    pressCircleDiameter: Dp = 72.dp,
    tapTrigger: Int = 0,
) {
    val playIcon = Icons.Rounded.PlayArrow
    val pauseIcon = Icons.Rounded.Pause
    val playPainter = rememberVectorPainter(playIcon)
    val pausePainter = rememberVectorPainter(pauseIcon)
    val motion = rememberPlayerPlayPauseMotion(
        isPlaying = isPlaying,
        active = !isLoading,
        reduceMotion = reduceMotion,
    )

    LaunchedEffect(tapTrigger) {
        if (tapTrigger > 0) motion.onTap()
    }

    val pressModifier = if (enablePressCircle && interactionSource != null) {
        Modifier.playerPlayPausePressCircle(
            motion = motion,
            interactionSource = interactionSource,
            tint = tint,
            glyphSize = size,
            diameter = pressCircleDiameter,
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .size(size)
            .then(pressModifier),
        contentAlignment = Alignment.Center,
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(size * 0.75f),
                strokeWidth = size * 0.08f,
                color = tint,
            )
        } else {
            PlayerPlayPauseGlyph(
                motion = motion,
                play = playIcon,
                pause = pauseIcon,
                playPainter = playPainter,
                pausePainter = pausePainter,
                contentDescription = if (isPlaying) "Pause" else "Play",
                tint = tint,
                modifier = Modifier.size(size),
            )
        }
    }
}
