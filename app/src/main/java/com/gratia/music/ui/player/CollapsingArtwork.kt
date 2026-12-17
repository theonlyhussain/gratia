/*
 * Artwork portal & corner compensation adapted from BitChord (https://github.com/kushagrasinghx/BitChord),
 * licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import coil.compose.AsyncImage
import com.gratia.music.ui.components.CoverArtFallback
import com.gratia.music.ui.components.PLAYER_ARTWORK_PX
import com.gratia.music.ui.components.rememberArtworkRequest
import com.gratia.music.ui.theme.GratiaTheme

/**
 * The now-playing artwork supporting both continuous docking with [MiniPlayer]
 * (`PlayerDock`) and continuous collapse into the compact Lyrics/Queue header.
 *
 * When docking (`0f < openFraction < 1f`), the artwork keeps its full layout slot inside
 * `HorizontalPager` cleanly unclipped, records itself (with corner-radius & shadow scaling
 * compensated for portal projection) into the host's [GraphicsLayer], and lets the unclipped
 * root draw the flying cover smoothly between MiniPlayer and ExpandedPlayer.
 */
@Composable
fun CollapsingArtwork(
    coverArtPath: String?,
    title: String,
    artist: String,
    isPlaying: Boolean,
    isDragging: Boolean,
    collapse: Float,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    fallbackUrl: String? = null,
    coverSource: String? = null,
    isCurrentPage: Boolean = true,
    dockOpenFractionProvider: () -> Float = { 1f },
    portalScaleProvider: () -> Float = { 1f },
    shouldRecordPortal: () -> Boolean = { false },
    shouldHideInPlaceWhenCollapsed: () -> Boolean = { false },
    onReportOpenArtCoords: (LayoutCoordinates) -> Unit = {},
    onRecordArtContent: (androidx.compose.ui.graphics.drawscope.ContentDrawScope.(() -> Unit) -> Unit)? = null,
) {
    // crossfadeMs = 0 ensures Coil renders the promoted MiniPlayer memory-cache preview bitmap
    // immediately on Frame 0 before swapping in the high-resolution decoded cover without flashing.
    val artRequest = rememberArtworkRequest(
        coverArtPath = coverArtPath,
        sizePx = PLAYER_ARTWORK_PX,
        crossfadeMs = 0,
        fallbackUrl = fallbackUrl,
        coverSource = coverSource,
    )

    val dock = LocalPlayerDock.current
    val density = LocalDensity.current

    val headerPadH = GratiaTheme.spacing.mediumLarge
    val headerPadV = GratiaTheme.spacing.small
    val creditsGap = GratiaTheme.spacing.mediumSmall
    val creditsProgress = ((collapse - CREDITS_START) / (1f - CREDITS_START)).coerceIn(0f, 1f)

    val restingScale = when {
        isDragging -> 0.97f
        isPlaying -> 1.0f
        else -> 0.98f
    }

    val cornerShapeCache = remember { CornerShapeCache() }
    val clipModifier = if (collapse > 0.01f) Modifier.clipToBounds() else Modifier

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .then(clipModifier)
    ) {
        val fullSize = minOf(
            maxWidth - HERO_PAD_H * 2,
            maxHeight - HERO_PAD_V * 2
        ).coerceAtLeast(HEADER_THUMB_SIZE)

        val artSize = lerp(fullSize, HEADER_THUMB_SIZE, collapse)
        val artLeft = lerp((maxWidth - fullSize) / 2, headerPadH, collapse)
        val artTop = lerp((maxHeight - fullSize) / 2, headerPadV, collapse)
        val restingCorner = lerp(HERO_CORNER, HEADER_CORNER, collapse)

        Box(
            modifier = Modifier
                .offset(x = artLeft, y = artTop)
                .size(artSize)
                .onGloballyPositioned { coords ->
                    if (isCurrentPage && collapse < 0.01f) {
                        onReportOpenArtCoords(coords)
                    }
                }
                .drawWithContent {
                    if (isCurrentPage && shouldRecordPortal() && onRecordArtContent != null) {
                        onRecordArtContent {
                            this@drawWithContent.drawContent()
                        }
                    } else if (!(isCurrentPage && shouldHideInPlaceWhenCollapsed())) {
                        drawContent()
                    }
                }
                .graphicsLayer {
                    val open = if (isCurrentPage && collapse < 0.01f) {
                        dockOpenFractionProvider().coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    // Paused/scrubbing slight scale relaxes back to 1.0f while docking so the
                    // landing tile aligns pixel-for-pixel with the mini-player thumbnail.
                    val openAdjustedIdle = restingScale + (1f - restingScale) * collapse
                    val s = if (open >= 1f) openAdjustedIdle else 1f + (openAdjustedIdle - 1f) * open
                    scaleX = s
                    scaleY = s
                }
                .graphicsLayer {
                    val open = if (isCurrentPage && collapse < 0.01f) {
                        dockOpenFractionProvider().coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    val targetCorner = if (dock != null && isCurrentPage && collapse < 0.01f && open < 1f) {
                        PlayerDock.interpolateCorner(dock.miniArtCorner(), restingCorner, open)
                    } else {
                        restingCorner
                    }
                    val scaleComp = if (open < 1f && isCurrentPage) {
                        portalScaleProvider().coerceAtLeast(0.05f)
                    } else {
                        1f
                    }
                    val cornerDp = (targetCorner / scaleComp).coerceAtLeast(0.dp)
                    shadowElevation = with(density) {
                        (SHADOW_ELEVATION * (1f - collapse) * open).dp.toPx()
                    }
                    shape = cornerShapeCache.get(cornerDp)
                    clip = true
                }
        ) {
            if (artRequest != null) {
                AsyncImage(
                    model = artRequest,
                    contentDescription = "$title cover art",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                CoverArtFallback(
                    title = title,
                    artist = artist,
                    size = artSize,
                    cornerRadius = 0.dp,
                    fontSize = GratiaTheme.typography.display.fontSize,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        if (creditsProgress > 0f) {
            val creditsLeft = artLeft + artSize + creditsGap
            val creditsWidth = (maxWidth - creditsLeft - headerPadH).coerceAtLeast(0.dp)

            Row(
                modifier = Modifier
                    .offset(x = creditsLeft, y = artTop)
                    .width(creditsWidth)
                    .height(HEADER_THUMB_SIZE)
                    .graphicsLayer { alpha = creditsProgress },
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactHeaderCredits(
                    title = title,
                    artist = artist,
                    isFavorite = isFavorite,
                    onToggleFavorite = onToggleFavorite,
                    onMoreClick = onMoreClick
                )
            }
        }
    }
}

private class CornerShapeCache {
    private var lastRadius = Dp.Unspecified
    private var lastShape: Shape = RectangleShape

    fun get(radius: Dp): Shape {
        if (radius != lastRadius) {
            lastRadius = radius
            lastShape = RoundedCornerShape(radius)
        }
        return lastShape
    }
}

/** The sleeve's resting padding, and so also its resting geometry. */
private val HERO_PAD_H = 32.dp
private val HERO_PAD_V = 16.dp
internal val HERO_CORNER = 16.dp
private const val SHADOW_ELEVATION = 24f

/** The compact header's square, matching [CompactPlayerHeader]'s own. */
private val HEADER_THUMB_SIZE = 48.dp
internal val HEADER_CORNER = 10.dp

private const val CREDITS_START = 0.45f
