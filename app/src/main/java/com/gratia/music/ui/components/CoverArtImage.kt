package com.gratia.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.gratia.music.ui.theme.GratiaTheme

/**
 * Reusable cover art image composable.
 * Renders cover art via lightweight [AsyncImage] (without nested SubcomposeLayout
 * overhead in scrolling lists) with fallback to [CoverArtFallback] initials on error or missing URL.
 */
@Composable
fun CoverArtImage(
    coverArtPath: String?,
    title: String,
    artist: String = "",
    size: Dp = 48.dp,
    cornerRadius: Dp = 8.dp,
    fontSize: TextUnit = 16.sp,
    modifier: Modifier = Modifier,
    fallbackUrl: String? = null,
    coverSource: String? = null,
) {
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val artRequest = rememberArtworkRequest(
        coverArtPath = coverArtPath,
        sizePx = sizePx,
        fallbackUrl = fallbackUrl,
        coverSource = coverSource,
    )

    if (artRequest != null) {
        var failed by remember(artRequest) { mutableStateOf(false) }
        val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(GratiaTheme.colors.surface)
                .semantics { contentDescription = "$title cover art" }
        ) {
            if (failed) {
                CoverArtFallback(
                    title = title,
                    artist = artist,
                    size = size,
                    cornerRadius = cornerRadius,
                    fontSize = fontSize,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                AsyncImage(
                    model = artRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { failed = true },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    } else {
        CoverArtFallback(
            title = title,
            artist = artist,
            size = size,
            cornerRadius = cornerRadius,
            fontSize = fontSize,
            modifier = modifier
        )
    }
}
