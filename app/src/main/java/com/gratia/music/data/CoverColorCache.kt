package com.gratia.music.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-memory cache for dominant colors extracted from cover art.
 * Extracts colors on IO thread, returns cached results on subsequent calls.
 */
object CoverColorCache {

    private val cache = LinkedHashMap<String, CoverColors>(32, 0.75f, true)
    private const val MAX_CACHE_SIZE = 50

    data class CoverColors(
        val dominant: Color,
        val darkMuted: Color,
        val vibrant: Color,
        val lightMuted: Color
    )

    // Gratia fallback colors
    val FALLBACK = CoverColors(
        dominant = Color(0xFF1B1716),   // Noir Black
        darkMuted = Color(0xFF630102),  // Maroon
        vibrant = Color(0xFF810100),    // Cherry Red
        lightMuted = Color(0xFF2D1E1D)
    )

    /**
     * Get cached colors for a song, or extract them from cover art.
     * Returns fallback colors if extraction fails or no cover exists.
     */
    suspend fun getColors(songId: String, coverArtPath: String?): CoverColors {
        val canonicalKey = com.gratia.music.artwork.ArtworkUrlTransformer.canonicalIdentity(coverArtPath) ?: ""
        val cacheKey = "$songId|$canonicalKey"
        synchronized(cache) {
            cache[cacheKey]?.let { return it }
        }

        if (coverArtPath.isNullOrBlank()) return FALLBACK

        return withContext(Dispatchers.IO) {
            try {
                val bitmap: Bitmap? = when {
                    coverArtPath.startsWith("http://") || coverArtPath.startsWith("https://") -> {
                        val context = com.gratia.music.GratiaApp.instance
                        val bucketPx = com.gratia.music.artwork.ArtworkQuality.PREVIEW.maxPx
                        val bucketKey = com.gratia.music.artwork.ArtworkUrlTransformer.bucketCacheKey(coverArtPath, bucketPx)
                        val request = coil.request.ImageRequest.Builder(context)
                            .data(
                                com.gratia.music.artwork.ArtworkUrlTransformer.transformForBucket(
                                    coverArtPath,
                                    bucketPx,
                                ) ?: coverArtPath
                            )
                            .size(100)
                            .apply {
                                if (bucketKey != null) {
                                    diskCacheKey(bucketKey)
                                    memoryCacheKey(coil.memory.MemoryCache.Key("$bucketKey#palette"))
                                }
                            }
                            .allowHardware(false)
                            .build()
                        val result = (coil.Coil.imageLoader(context).execute(request) as? coil.request.SuccessResult)?.drawable
                        (result as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    }
                    coverArtPath.startsWith("content://") -> {
                        val context = com.gratia.music.GratiaApp.instance
                        val uri = android.net.Uri.parse(coverArtPath)
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeStream(stream, null, options)
                            val maxDim = maxOf(options.outWidth, options.outHeight)
                            val sample = maxOf(1, maxDim / 100)
                            context.contentResolver.openInputStream(uri)?.use { stream2 ->
                                val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
                                BitmapFactory.decodeStream(stream2, null, decodeOptions)
                            }
                        }
                    }
                    else -> {
                        val path = if (coverArtPath.startsWith("file://")) {
                            android.net.Uri.parse(coverArtPath).path ?: ""
                        } else {
                            coverArtPath
                        }
                        val file = java.io.File(path)
                        if (file.exists()) {
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, options)
                            val maxDim = maxOf(options.outWidth, options.outHeight)
                            options.inSampleSize = maxOf(1, maxDim / 100)
                            options.inJustDecodeBounds = false
                            val b = BitmapFactory.decodeFile(file.absolutePath, options)
                            b
                        } else null
                    }
                }

                if (bitmap == null) return@withContext FALLBACK

                val palette = Palette.from(bitmap).maximumColorCount(8).generate()
                if (!coverArtPath.startsWith("http")) {
                    bitmap.recycle()
                }

                val colors = CoverColors(
                    dominant = palette.getDominantColor(0xFF1B1716.toInt()).toComposeColor(),
                    darkMuted = palette.getDarkMutedColor(0xFF630102.toInt()).toComposeColor(),
                    vibrant = palette.getVibrantColor(0xFF810100.toInt()).toComposeColor(),
                    lightMuted = palette.getLightMutedColor(0xFF2D1E1D.toInt()).toComposeColor()
                )

                synchronized(cache) {
                    cache[cacheKey] = colors
                    if (cache.size > MAX_CACHE_SIZE) {
                        cache.remove(cache.keys.first())
                    }
                }

                colors
            } catch (e: Exception) {
                FALLBACK
            }
        }
    }

    fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    private fun Int.toComposeColor(): Color = Color(this)
}
