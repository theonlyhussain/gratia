package com.gratia.music.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.gratia.music.ui.theme.GratiaTheme

/**
 * Cinematic blurred background for the player.
 * Mimics the industry standard by heavily blurring the album artwork.
 */
@Composable
fun PlayerBackground(
    coverArtPath: String?,
    dominantColor: Color,
    modifier: Modifier = Modifier
) {
    val motion = GratiaTheme.motion

    // Smooth color crossfade for the ambient tint when song changes
    val ambientTint by animateColorAsState(
        targetValue = dominantColor.copy(alpha = 0.22f),
        animationSpec = tween(motion.hero, easing = motion.standardEasing),
        label = "bgAmbientTint"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0D0D0E))
    ) {
        if (coverArtPath != null) {
            AsyncImage(
                model = coverArtPath,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    // Scale up by 30% so the heavy blur does not pull in dark window border edges
                    .graphicsLayer {
                        scaleX = 1.3f
                        scaleY = 1.3f
                        alpha = 0.75f
                    }
                    // Atmospheric multi-pass blur for deep, smooth diffusion matching the reference
                    .blur(radius = 80.dp)
            )
        }

        // Ambient artwork-derived color tint to harmonize the palette
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ambientTint)
        )

        // Vertical vignette scrim: darker at top (status bar) and bottom (controls),
        // leaving the lyrics reading zone rich in color yet high in contrast
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.40f),
                        0.35f to Color.Black.copy(alpha = 0.18f),
                        0.70f to Color.Black.copy(alpha = 0.35f),
                        1.0f to Color.Black.copy(alpha = 0.72f)
                    )
                )
        )
    }
}

