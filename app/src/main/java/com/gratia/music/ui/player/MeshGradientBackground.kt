/*
 * Copyright (C) 2026 Kushagra Singh / BitChord contributors
 * Modified for Gratia by Hussain / Gratia contributors, 2026
 * Licensed under the GNU General Public License v3.0
 *
 * Adapted from BitChord's MeshGradient architecture (PlayerTheme.LEGACY):
 * https://github.com/kushagrasinghx/BitChord
 *
 * Modifications for Gratia: integrated with Coil 2 image requests, androidx.palette,
 * Android ColorUtils, and Gratia's SettingsDataStore reduced-motion preference.
 */
package com.gratia.music.ui.player

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.SuccessResult
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.ui.components.rememberArtworkRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal val LegacyMeshFallbackColors = listOf(
    Color(0xFF3A1C71),
    Color(0xFFD76D77),
    Color(0xFF2B5876),
    Color(0xFFFFAF7B),
)

private const val FADE_CURVE_STOPS = 8
private const val BLOB_ALPHA = 0.85f
private const val DRIFT_RADIANS = (PI * 0.45f).toFloat()
private const val PALETTE_BITMAP_PX = 128

/** The four mesh colours, wrapped so the backdrop can skip recomposition. */
@Immutable
data class MeshPalette(val colors: List<Color>)

/**
 * Four luminous artwork-sampled colour blobs drawn as soft radial gradients,
 * drifting gracefully when a track starts or changes and settling to rest so idle
 * playback incurs zero per-frame blur overhead.
 */
@Composable
fun MeshGradientBackground(
    palette: MeshPalette,
    modifier: Modifier = Modifier,
    trackKey: Any? = null,
    driftMillis: Int = 8_000,
    continuous: Boolean = false,
    blurRadius: Dp = 64.dp,
    animated: Boolean = true,
    colorFadeMillis: Int = 1400,
    paused: Boolean = false,
) {
    val context = LocalContext.current
    val settings = remember(context) { SettingsDataStore(context) }
    val reduceAnimation by settings.reduceAnimationFlow.collectAsState(initial = false)

    val tuned = remember(palette) { palette.tunedSlots() }

    val colorSpec: AnimationSpec<Color> =
        if (reduceAnimation || !animated) snap() else tween(colorFadeMillis)
    val animatedColors = tuned.mapIndexed { index, color ->
        animateColorAsState(color, colorSpec, label = "legacyMeshColor$index")
    }
    val baseColor by animateColorAsState(
        targetValue = tuned.first().dimmed(),
        animationSpec = colorSpec,
        label = "legacyMeshBase",
    )

    // Read inside the draw lambda so phase animation invalidates only drawing.
    val phase = remember { Animatable(0f) }
    LaunchedEffect(trackKey, reduceAnimation, continuous, animated, paused) {
        when {
            !animated || reduceAnimation -> phase.snapTo(0f)
            paused -> Unit
            continuous -> while (isActive) {
                phase.animateTo(
                    targetValue = phase.value + (2 * PI).toFloat(),
                    animationSpec = tween(driftMillis * 4, easing = LinearEasing),
                )
            }
            else -> phase.animateTo(
                targetValue = phase.value + DRIFT_RADIANS,
                animationSpec = tween(driftMillis, easing = FastOutSlowInEasing),
            )
        }
    }

    val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.blur(blurRadius)
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer {
                scaleX = 1.3f
                scaleY = 1.3f
            }
            .background(baseColor)
            .then(blurModifier),
    ) {
        val anchors = listOf(
            Offset(0.20f, 0.25f),
            Offset(0.80f, 0.20f),
            Offset(0.75f, 0.80f),
            Offset(0.25f, 0.75f),
        )
        val speeds = listOf(1f, -0.7f, 0.85f, -1.15f)
        val drift = phase.value
        val radius = size.maxDimension * 0.62f

        animatedColors.forEachIndexed { index, state ->
            val color = state.value
            val anchor = anchors[index]
            val center = Offset(
                x = (anchor.x + 0.16f * cos(drift * speeds[index] + index * 1.7f)) * size.width,
                y = (anchor.y + 0.16f * sin(drift * speeds[index] * 0.9f + index * 2.3f)) * size.height,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = Array(FADE_CURVE_STOPS + 1) { i ->
                        val t = i / FADE_CURVE_STOPS.toFloat()
                        t to color.copy(alpha = BLOB_ALPHA * (1f - smootherStep(t)))
                    },
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }

        // Subtle dark contrast scrim so foreground white typography and controls stay legible.
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Black.copy(alpha = 0.10f),
                    Color.Black.copy(alpha = 0.38f),
                ),
            ),
        )
    }
}

private val artworkPaletteCache = object : LinkedHashMap<String, MeshPalette>(0, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, MeshPalette>) = size > 16
}

/**
 * Loads the artwork via Coil and extracts a 4-color palette off the main thread.
 * Re-extracts cleanly when [imageUrl] or [fallbackUrl] changes and ignores superseded results.
 */
@Composable
fun rememberArtworkColors(
    imageUrl: String?,
    fallbackUrl: String? = null,
    coverSource: String? = null,
): MeshPalette {
    val context = LocalContext.current
    val resolvedKey = remember(imageUrl, fallbackUrl) {
        (imageUrl ?: fallbackUrl).orEmpty()
    }
    var palette by remember(resolvedKey) {
        mutableStateOf(
            resolvedKey.takeIf { it.isNotBlank() }?.let(artworkPaletteCache::get)
                ?: MeshPalette(LegacyMeshFallbackColors),
        )
    }

    val request = if (imageUrl != null || fallbackUrl != null) {
        rememberArtworkRequest(
            coverArtPath = imageUrl ?: fallbackUrl,
            sizePx = PALETTE_BITMAP_PX,
            crossfadeMs = 0,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
        )
    } else {
        null
    }

    LaunchedEffect(resolvedKey, request) {
        if (resolvedKey.isBlank() || request == null) {
            palette = MeshPalette(LegacyMeshFallbackColors)
            return@LaunchedEffect
        }
        artworkPaletteCache[resolvedKey]?.let { cached ->
            palette = cached
            return@LaunchedEffect
        }

        val pixelRequest = request.newBuilder()
            .size(PALETTE_BITMAP_PX)
            .memoryCacheKey(MemoryCache.Key("$resolvedKey#meshPalette"))
            .allowHardware(false)
            .crossfade(false)
            .build()

        val result = context.imageLoader.execute(pixelRequest)
        if (!isActive) return@LaunchedEffect
        val bitmap = (result as? SuccessResult)?.drawable?.let { drawable ->
            (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        } ?: return@LaunchedEffect

        val extracted = withContext(Dispatchers.Default) {
            MeshPalette(paletteOf(bitmap))
        }
        if (!isActive) return@LaunchedEffect
        artworkPaletteCache[resolvedKey] = extracted
        palette = extracted
    }

    return palette
}

internal fun smootherStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * x * (x * (x * 6f - 15f) + 10f)
}

internal fun paletteOf(bitmap: Bitmap): List<Color> {
    if (bitmap.width <= 0 || bitmap.height <= 0) return LegacyMeshFallbackColors
    val safeBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return LegacyMeshFallbackColors
    } else {
        bitmap
    }
    fun swatchesOf(clearFilters: Boolean): List<Color> {
        val builder = Palette.from(safeBitmap).maximumColorCount(24)
        if (clearFilters) builder.clearFilters()
        return builder.generate().swatches
            .sortedByDescending { it.population }
            .map { Color(it.rgb) }
    }

    val found = swatchesOf(clearFilters = false).ifEmpty {
        // Fallback for dark/monochrome covers rejected by default Palette filters.
        swatchesOf(clearFilters = true)
    }
    return selectFourMeshColors(found)
}

internal fun selectFourMeshColors(rawSwatches: List<Color>): List<Color> {
    val distinct = rawSwatches.distinctEnough()
    return when {
        distinct.isEmpty() -> LegacyMeshFallbackColors
        distinct.size >= 4 -> distinct.take(4)
        else -> distinct.expandedToFour()
    }
}

internal fun List<Color>.distinctEnough(): List<Color> {
    val kept = mutableListOf<Color>()
    forEach { color -> if (kept.none { it.isCloseTo(color) }) kept += color }
    return kept
}

private fun Color.isCloseTo(other: Color): Boolean {
    val a = hsl()
    val b = other.hsl()
    val hueGap = abs(a[0] - b[0]).let { min(it, 360f - it) }
    return hueGap < 15f && abs(a[2] - b[2]) < 0.12f
}

internal fun List<Color>.expandedToFour(): List<Color> {
    if (isEmpty()) return LegacyMeshFallbackColors
    val out = toMutableList()
    var step = 1
    while (out.size < 4) {
        out += this[(out.size - size) % size].shifted(24f * step, 0.12f * step)
        step++
    }
    return out
}

private fun Color.shifted(hue: Float, lightness: Float): Color {
    val hsl = hsl()
    hsl[0] = (hsl[0] + hue) % 360f
    hsl[2] = (hsl[2] + lightness).coerceIn(0.2f, 0.7f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun Color.hsl(): FloatArray =
    FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }

internal fun MeshPalette.tunedSlots(): List<Color> =
    (colors.ifEmpty { LegacyMeshFallbackColors } + LegacyMeshFallbackColors)
        .take(4)
        .map { it.tuned() }

internal fun Color.tuned(): Color {
    val hsl = hsl()
    hsl[1] = (hsl[1] * 1.35f).coerceAtMost(1f)
    hsl[2] = hsl[2].coerceIn(0.28f, 0.58f)
    return Color(ColorUtils.HSLToColor(hsl))
}

internal fun Color.dimmed(): Color {
    val hsl = hsl()
    hsl[2] = 0.12f
    return Color(ColorUtils.HSLToColor(hsl))
}
