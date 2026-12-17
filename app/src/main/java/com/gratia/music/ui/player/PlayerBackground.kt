package com.gratia.music.ui.player

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.gratia.music.ui.components.ROW_ARTWORK_PX
import com.gratia.music.ui.components.rememberArtworkRequest
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private const val BLUR_SOURCE_PX = 64
private const val BG_BLUR_RADIUS = 8
private const val BG_BLUR_PASSES = 3

private object BlurredArtworkCache {
    private val cache = object : LruCache<String, ImageBitmap>(24) {}

    @Synchronized
    fun get(key: String): ImageBitmap? = cache.get(key)

    @Synchronized
    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }
}

/**
 * Separable edge-clamped multi-pass box blur on an ARGB pixel array.
 * Running over a tiny [BLUR_SOURCE_PX] texture takes < 0.5 ms on CPU and produces
 * a smooth Gaussian-like backdrop without GPU RenderEffect offscreen stalls.
 */
internal fun boxBlurArgb(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    passes: Int = BG_BLUR_PASSES,
): IntArray {
    if (width <= 0 || height <= 0 || pixels.size < width * height || radius <= 0 || passes <= 0) {
        return pixels.copyOf()
    }
    var src = pixels.copyOf()
    var tmp = IntArray(width * height)
    val kernelSize = radius * 2 + 1

    repeat(passes) {
        // Horizontal pass with edge clamping so borders keep full saturation/alpha.
        for (y in 0 until height) {
            val rowOffset = y * width
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -radius..radius) {
                val x = k.coerceIn(0, width - 1)
                val px = src[rowOffset + x]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until width) {
                tmp[rowOffset + x] =
                    (0xFF shl 24) or
                        ((rSum / kernelSize) shl 16) or
                        ((gSum / kernelSize) shl 8) or
                        (bSum / kernelSize)

                val removeX = (x - radius).coerceIn(0, width - 1)
                val addX = (x + radius + 1).coerceIn(0, width - 1)
                val outPx = src[rowOffset + removeX]
                val inPx = src[rowOffset + addX]
                rSum += ((inPx shr 16) and 0xFF) - ((outPx shr 16) and 0xFF)
                gSum += ((inPx shr 8) and 0xFF) - ((outPx shr 8) and 0xFF)
                bSum += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }

        // Vertical pass with edge clamping.
        for (x in 0 until width) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -radius..radius) {
                val y = k.coerceIn(0, height - 1)
                val px = tmp[y * width + x]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until height) {
                src[y * width + x] =
                    (0xFF shl 24) or
                        ((rSum / kernelSize) shl 16) or
                        ((gSum / kernelSize) shl 8) or
                        (bSum / kernelSize)

                val removeY = (y - radius).coerceIn(0, height - 1)
                val addY = (y + radius + 1).coerceIn(0, height - 1)
                val outPx = tmp[removeY * width + x]
                val inPx = tmp[addY * width + x]
                rSum += ((inPx shr 16) and 0xFF) - ((outPx shr 16) and 0xFF)
                gSum += ((inPx shr 8) and 0xFF) - ((outPx shr 8) and 0xFF)
                bSum += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }
    return src
}

private fun blurBitmapToImage(source: Bitmap, radius: Int): ImageBitmap? {
    if (source.width <= 0 || source.height <= 0) return null
    val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.HARDWARE) {
        source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    } else {
        source
    }
    val scaled = if (readable.width != BLUR_SOURCE_PX || readable.height != BLUR_SOURCE_PX) {
        Bitmap.createScaledBitmap(readable, BLUR_SOURCE_PX, BLUR_SOURCE_PX, true)
    } else {
        readable
    }
    val argb = if (scaled.config != Bitmap.Config.ARGB_8888) {
        scaled.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        scaled
    } ?: return null

    val pixels = IntArray(BLUR_SOURCE_PX * BLUR_SOURCE_PX)
    argb.getPixels(pixels, 0, BLUR_SOURCE_PX, 0, 0, BLUR_SOURCE_PX, BLUR_SOURCE_PX)
    val blurred = boxBlurArgb(pixels, BLUR_SOURCE_PX, BLUR_SOURCE_PX, radius = radius)
    val out = Bitmap.createBitmap(blurred, BLUR_SOURCE_PX, BLUR_SOURCE_PX, Bitmap.Config.ARGB_8888)
    return out.asImageBitmap()
}

/**
 * Loads and caches a pre-blurred low-resolution [ImageBitmap] for ambient backdrops.
 * Reuses the disk cache key from [request] and never triggers per-frame GPU blur passes.
 */
@Composable
internal fun rememberBlurredArtworkBitmap(
    request: ImageRequest?,
    blurRadiusPx: Int = BG_BLUR_RADIUS,
): ImageBitmap? {
    val context = LocalContext.current
    val cacheKey = remember(request, blurRadiusPx) {
        if (request == null) null
        else "${request.diskCacheKey ?: request.data}|r$blurRadiusPx"
    }
    var imageBitmap by remember(cacheKey) {
        mutableStateOf(cacheKey?.let(BlurredArtworkCache::get))
    }

    LaunchedEffect(cacheKey) {
        val key = cacheKey ?: return@LaunchedEffect
        if (request == null) return@LaunchedEffect
        BlurredArtworkCache.get(key)?.let { cached ->
            imageBitmap = cached
            return@LaunchedEffect
        }

        val softReq = request.newBuilder()
            .size(BLUR_SOURCE_PX)
            .memoryCacheKey(MemoryCache.Key("$key#src"))
            .allowHardware(false)
            .crossfade(false)
            .build()

        val result = context.imageLoader.execute(softReq)
        val bitmap = (result as? SuccessResult)?.drawable?.let { drawable ->
            (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        } ?: return@LaunchedEffect

        val built = withContext(Dispatchers.Default) {
            blurBitmapToImage(bitmap, radius = blurRadiusPx)
        }
        if (built != null) {
            BlurredArtworkCache.put(key, built)
            imageBitmap = built
        }
    }

    return imageBitmap
}

/** Draw an [ImageBitmap] scaled with ContentScale.Crop and bilinear filtering. */
internal fun DrawScope.drawCropImage(image: ImageBitmap, alpha: Float) {
    if (alpha <= 0.001f || size.width <= 0f || size.height <= 0f) return
    val scale = max(size.width / image.width.toFloat(), size.height / image.height.toFloat())
    val dstW = (image.width * scale).roundToInt().coerceAtLeast(1)
    val dstH = (image.height * scale).roundToInt().coerceAtLeast(1)
    val dstX = ((size.width - dstW) / 2f).roundToInt()
    val dstY = ((size.height - dstH) / 2f).roundToInt()
    drawImage(
        image = image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset(dstX, dstY),
        dstSize = IntSize(dstW, dstH),
        alpha = alpha,
        filterQuality = FilterQuality.High,
    )
}

/**
 * Cinematic blurred background for the player.
 * Uses a cached CPU-blurred low-res texture upscaled on the GPU sampler so
 * backdrop crossfades and sheet transitions stay at native frame rate with zero
 * full-screen RenderEffect blur stalls.
 */
@Composable
fun PlayerBackground(
    coverArtPath: String?,
    dominantColor: Color,
    modifier: Modifier = Modifier,
    fallbackUrl: String? = null,
    coverSource: String? = null,
    playerTheme: com.gratia.music.data.PlayerTheme = com.gratia.music.data.PlayerTheme.SIMPLE,
    trackKey: Any? = coverArtPath ?: fallbackUrl,
    isNormalMode: Boolean = true,
) {
    when (playerTheme) {
        com.gratia.music.data.PlayerTheme.LEGACY -> {
            val meshPalette = rememberArtworkColors(
                imageUrl = coverArtPath,
                fallbackUrl = fallbackUrl,
                coverSource = coverSource,
            )
            MeshGradientBackground(
                palette = meshPalette,
                trackKey = trackKey,
                modifier = modifier,
            )
            return
        }
        com.gratia.music.data.PlayerTheme.DEFAULT -> if (isNormalMode) {
            val mesh = com.gratia.music.ui.components.rememberArtworkMesh(
                imageUrl = coverArtPath ?: fallbackUrl,
            )
            com.gratia.music.ui.components.ArtworkMeshBackdrop(
                mesh = mesh,
                seam = androidx.compose.ui.unit.Dp(0f),
                modifier = modifier,
            )
            if (mesh != null) return
        }
        else -> Unit
    }

    val motion = GratiaTheme.motion

    // Smooth color crossfade for the ambient tint when song changes
    val ambientTint by animateColorAsState(
        targetValue = dominantColor.copy(alpha = 0.22f),
        animationSpec = tween(motion.hero, easing = motion.standardEasing),
        label = "bgAmbientTint"
    )

    val baseRequest = if (coverArtPath != null || fallbackUrl != null) {
        rememberArtworkRequest(
            coverArtPath = coverArtPath ?: fallbackUrl,
            sizePx = ROW_ARTWORK_PX,
            crossfadeMs = 0,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
        )
    } else {
        null
    }
    val targetBitmap = rememberBlurredArtworkBitmap(baseRequest, blurRadiusPx = BG_BLUR_RADIUS)

    var shownBitmap by remember { mutableStateOf(targetBitmap) }
    var incomingBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(0f) }

    LaunchedEffect(targetBitmap) {
        val next = targetBitmap
        if (next == null) {
            shownBitmap = null
            incomingBitmap = null
            return@LaunchedEffect
        }
        incomingBitmap?.let { shownBitmap = it }
        incomingBitmap = null
        val current = shownBitmap
        if (next === current) return@LaunchedEffect
        if (current == null) {
            shownBitmap = next
            return@LaunchedEffect
        }
        incomingBitmap = next
        fade.snapTo(0f)
        fade.animateTo(1f, tween(durationMillis = motion.normal, easing = motion.standardEasing))
        shownBitmap = next
        incomingBitmap = null
    }

    val vignetteBrush = remember {
        Brush.verticalGradient(
            0.0f to Color.Black.copy(alpha = 0.40f),
            0.35f to Color.Black.copy(alpha = 0.18f),
            0.70f to Color.Black.copy(alpha = 0.35f),
            1.0f to Color.Black.copy(alpha = 0.72f)
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0D0D0E))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            shownBitmap?.let { drawCropImage(it, alpha = 0.75f) }
            incomingBitmap?.let { drawCropImage(it, alpha = 0.75f * fade.value) }
            drawRect(color = ambientTint)
            drawRect(brush = vignetteBrush)
        }
    }
}
