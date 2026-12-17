package com.gratia.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.model.MusicSource
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.musicSource
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.glassContentColor
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.theme.GratiaTheme

/**
 * The one collection-detail design, shared by local and remote collections.
 *
 * Both the offline album page and the online album page are the same screen:
 * a safe-area-aware back control, a centered square sleeve, the title, the
 * artist, the actions, then the track list. Nothing here is device-specific —
 * the sleeve is a token and every gutter comes from [GratiaTheme.spacing] — so
 * the page keeps its proportions on a small phone and a tablet alike.
 */

/** The square sleeve both collection pages open with. */
val CollectionArtworkSize: Dp = 240.dp

/** Corner radius of the sleeve, matched by local playlist covers. */
val CollectionArtworkCorner: Dp = 12.dp

/**
 * Whether a track row in a collection list draws its individual artwork.
 *
 * This is decided from the track's *origin* — the same field the player uses
 * ([SongEntity.musicSource]) — never from whether an artwork URL happens to be
 * null, whether a load failed, or whether the file exists. Local library files
 * and downloaded remote tracks keep their artwork; a remote track that is
 * streamed from the catalogue shows text only in a collection list.
 *
 * Downloaded remote tracks are intentionally included: they keep remote
 * identity, and where the local artwork is available it is real artwork.
 */
fun SongEntity.showsTrackArtwork(): Boolean =
    musicSource != MusicSource.YOUTUBE_MUSIC

/**
 * One row of a collection's track list.
 *
 * Local rows keep their 48dp artwork; remote rows are text-only and the title
 * starts where the artwork used to — there is no blank thumbnail slot and no
 * request is made for a per-track image. Everything else (number, artist,
 * duration, currently-playing indicator, overflow menu) is the shared row.
 */
@Composable
fun CollectionTrackRow(
    song: SongEntity,
    index: Int,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onMoreClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    showArtwork: Boolean = song.showsTrackArtwork(),
) {
    SongRow(
        song = song,
        index = index,
        isActive = isActive,
        isPlaying = isPlaying,
        onClick = onClick,
        onLongClick = onLongClick,
        onMoreClick = onMoreClick,
        showArtwork = showArtwork,
        modifier = modifier
    )
}

/**
 * The header every collection page shares: one safe-area-aware back control on
 * the left and an optional collection-level action on the right (save, more).
 */
@Composable
fun CollectionDetailHeader(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(
                horizontal = GratiaTheme.spacing.medium,
                vertical = GratiaTheme.spacing.medium
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CollectionHeaderButton(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            onClick = onBack
        )
        trailing()
    }
}

/** The round surface button the header and collection actions use. */
@Composable
fun CollectionHeaderButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glassState = LocalLiquidGlassState.current
    val surfaceModifier = if (glassState.isActive) {
        modifier
            .size(44.dp)
            .liquidGlassChrome(
                shape = CircleShape,
                preset = GlassPreset.HEADER_CONTROL,
            )
    } else {
        modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(GratiaTheme.colors.surface)
            .border(0.75.dp, GratiaTheme.colors.glassBorder, CircleShape)
    }

    Box(
        modifier = surfaceModifier.clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (glassState.isActive) glassContentColor(glassState.isDark) else GratiaTheme.colors.textPrimary,
            modifier = Modifier.size(GratiaTheme.icons.normal)
        )
    }
}

/**
 * The centered square sleeve, collection title, owner and metadata.
 *
 * [artwork] may be a local file path or an http(s) URL; [CoverArtImage] picks
 * the right loader. When the caller has a composite cover of its own (a local
 * playlist's custom image over a collage/gradient fallback) it supplies
 * [artworkOverride] instead, and still gets the same size, gutter and title
 * block as every other collection.
 */
@Composable
fun CollectionDetailHero(
    artwork: String?,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    meta: String? = null,
    onSubtitleClick: (() -> Unit)? = null,
    artworkSize: Dp = CollectionArtworkSize,
    artworkOverride: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = GratiaTheme.spacing.mediumLarge),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (artworkOverride != null) {
            artworkOverride()
        } else {
            CoverArtImage(
                coverArtPath = artwork,
                title = title,
                artist = subtitle ?: "",
                size = artworkSize,
                cornerRadius = CollectionArtworkCorner,
                fontSize = 40.sp
            )
        }

        Spacer(Modifier.height(GratiaTheme.spacing.large))

        GratiaText(
            text = title,
            style = GratiaTheme.typography.title,
            color = GratiaTheme.colors.textPrimary,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(GratiaTheme.spacing.extraSmall))
            GratiaText(
                text = subtitle,
                style = GratiaTheme.typography.body,
                color = GratiaTheme.colors.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onSubtitleClick != null) Modifier.clickable(onClick = onSubtitleClick)
                        else Modifier
                    ),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!meta.isNullOrBlank()) {
            Spacer(Modifier.height(GratiaTheme.spacing.extraSmall))
            GratiaText(
                text = meta,
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Play — the collection's primary action, full width and accent-filled — with
 * Shuffle beside it when the collection supports it. Both keep the existing
 * queue path: the screen supplies the [SongEntity] list and playback origin.
 */
@Composable
fun CollectionDetailActions(
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    onShuffle: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = GratiaTheme.spacing.mediumLarge),
        horizontalArrangement = Arrangement.spacedBy(GratiaTheme.spacing.mediumSmall)
    ) {
        // The wide Play of the reference screen: full width when it is the only
        // action, the same Gratia surface button the offline page has always
        // used, and never a smaller or differently-styled primary.
        GratiaButton(
            text = "Play",
            icon = Icons.Default.PlayArrow,
            onClick = onPlay,
            modifier = Modifier
                .weight(1f)
                .height(52.dp),
            backgroundColor = GratiaTheme.colors.surfaceHover,
            contentColor = GratiaTheme.colors.textPrimary,
            useLiquidGlass = true,
            glassPreset = GlassPreset.PANEL_CARD,
        )
        if (onShuffle != null) {
            GratiaButton(
                text = "Shuffle",
                icon = Icons.Default.Shuffle,
                onClick = onShuffle,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                backgroundColor = GratiaTheme.colors.surface,
                contentColor = GratiaTheme.colors.textPrimary,
                useLiquidGlass = true,
                glassPreset = GlassPreset.PANEL_CARD,
            )
        }
    }
}
