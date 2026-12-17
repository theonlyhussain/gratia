package com.gratia.music.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gratia.music.ui.components.AnimatedText
import com.gratia.music.ui.components.CoverArtImage
import com.gratia.music.ui.components.GratiaIcon
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassIconButton
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.theme.GratiaTheme

/**
 * Compact player header shown at the top when in Lyrics or Queue mode.
 *
 * Layout: [Artwork 48dp] [Title / Artist] [★] [⋯]
 *
 * Matches the Apple Music compact header pattern visible in the reference
 * screenshots — small artwork thumbnail inline with track info and action buttons.
 */
@Composable
fun CompactPlayerHeader(
    coverArtPath: String?,
    title: String,
    artist: String,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    onArtistClick: () -> Unit = {},
    fallbackUrl: String? = null,
    coverSource: String? = null,
    coverModifier: Modifier = Modifier,
    creditsModifier: Modifier = Modifier,
    isPlaying: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = GratiaTheme.spacing.mediumLarge, vertical = GratiaTheme.spacing.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Small artwork thumbnail
        Box(modifier = coverModifier) {
            CoverArtImage(
                coverArtPath = coverArtPath,
                title = title,
                artist = artist,
                size = 48.dp,
                cornerRadius = 10.dp,
                fallbackUrl = fallbackUrl,
                coverSource = coverSource,
            )
        }

        Spacer(Modifier.width(GratiaTheme.spacing.mediumSmall))

        Row(
            modifier = Modifier
                .weight(1f)
                .then(creditsModifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactHeaderCredits(
                title = title,
                artist = artist,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
                onMoreClick = onMoreClick,
                onArtistClick = onArtistClick,
                isPlaying = isPlaying,
            )
        }
    }
}

/**
 * Everything in the header to the right of the artwork: the title and artist,
 * and the two buttons after them.
 *
 * Split out so the collapsing sleeve can put the very same row beside its own
 * square as it settles — see [CollapsingArtwork]. Written once, the two cannot
 * drift: the row the sleeve hands over to *is* the row, not a copy of it held in
 * step by hand. It is a [RowScope] extension for that reason and no other, since
 * the title's `weight` only means anything inside the header's own row.
 */
@Composable
internal fun RowScope.CompactHeaderCredits(
    title: String,
    artist: String,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    onArtistClick: () -> Unit = {},
    isPlaying: Boolean = true,
) {
    // Song title + artist
    Column(modifier = Modifier.weight(1f)) {
        AnimatedText(
            text = title,
            style = GratiaTheme.typography.body.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
            ),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fadeDurationMs = GratiaTheme.motion.normal,
            isMarquee = isPlaying
        )
        AnimatedText(
            text = artist,
            style = GratiaTheme.typography.caption,
            color = Color.White.copy(alpha = 0.68f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fadeDurationMs = GratiaTheme.motion.normal,
            isMarquee = false,
            modifier = Modifier
                .defaultMinSize(minHeight = 28.dp)
                .clickable(role = Role.Button, onClick = onArtistClick)
                .padding(vertical = 2.dp)
                .testTag("compact_player_header_artist")
        )
    }

    Spacer(Modifier.width(GratiaTheme.spacing.small))

    // Favorite star
    CompactFavoriteButton(
        isFavorite = isFavorite,
        onToggle = onToggleFavorite
    )

    Spacer(Modifier.width(GratiaTheme.spacing.small))

    // More button
    CompactMoreButton(onClick = onMoreClick)
}

@Composable
private fun CompactFavoriteButton(
    isFavorite: Boolean,
    onToggle: () -> Unit
) {
    val view = LocalView.current
    val haptics = GratiaTheme.haptics
    val glassState = LocalLiquidGlassState.current

    val starColor by animateColorAsState(
        targetValue = if (isFavorite) Color.White else Color.White.copy(alpha = 0.85f),
        animationSpec = tween(200),
        label = "compactStarColor"
    )

    LiquidGlassIconButton(
        icon = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
        contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
        onClick = {
            haptics.medium(view)
            onToggle()
        },
        size = 36.dp,
        iconSize = 18.dp,
        preset = GlassPreset.PLAYER_CONTROL,
        tint = starColor,
        normalBackgroundColor = if (glassState.isDark) Color(0xFF282830) else Color(0xFF2E2E36),
        glassTintColor = if (isFavorite) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.12f),
    )
}

@Composable
private fun CompactMoreButton(onClick: () -> Unit) {
    val view = LocalView.current
    val haptics = GratiaTheme.haptics
    val glassState = LocalLiquidGlassState.current

    LiquidGlassIconButton(
        icon = Icons.Default.MoreHoriz,
        contentDescription = "More options",
        onClick = {
            haptics.medium(view)
            onClick()
        },
        size = 36.dp,
        iconSize = 18.dp,
        preset = GlassPreset.PLAYER_CONTROL,
        tint = Color.White.copy(alpha = 0.9f),
        normalBackgroundColor = if (glassState.isDark) Color(0xFF282830) else Color(0xFF2E2E36),
        glassTintColor = Color.White.copy(alpha = 0.12f),
    )
}
