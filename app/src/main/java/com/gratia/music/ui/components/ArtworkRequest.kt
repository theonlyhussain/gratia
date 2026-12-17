package com.gratia.music.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil.Coil
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.Disposable
import coil.request.ImageRequest
import com.gratia.music.artwork.ArtworkQuality
import com.gratia.music.artwork.ArtworkResolutionInterceptor
import com.gratia.music.artwork.ArtworkResolver
import com.gratia.music.artwork.ArtworkUrlTransformer
import com.gratia.music.data.network.NetworkMonitor
import java.util.concurrent.atomic.AtomicReference

/**
 * Standard artwork resolution targets aligned with CDN cache buckets.
 */
enum class ArtworkRequestSize(val sizePx: Int) {
    MINI(ROW_ARTWORK_PX),
    MEDIUM(MEDIUM_ARTWORK_PX),
    EXPANDED(PLAYER_ARTWORK_PX),
    COLLECTION_HERO(LARGE_ARTWORK_PX)
}

/**
 * Builds a bucketed, progressive [ImageRequest] with isolated disk/memory keys
 * so thumbnail decodes never poison full-resolution artwork, while instantaneously
 * promoting any smaller cached bitmap as a zero-flicker preview placeholder.
 */
@Composable
fun rememberArtworkRequest(
    coverArtPath: String?,
    sizePx: Int,
    crossfadeMs: Int = 200,
    fallbackUrl: String? = null,
    coverSource: String? = null,
    preserveAspectRatio: Boolean = false,
): ImageRequest? {
    val context = LocalContext.current
    val overrideOnline = com.gratia.music.ui.LocalIsRemoteNetworkAllowed.current
    val isOnline = overrideOnline ?: run {
        val appOnlineDataState = remember(context) {
            (context.applicationContext as? com.gratia.music.GratiaApp)?.onlineDataEnabledState
        }
        val onlineDataEnabled by if (appOnlineDataState != null) {
            appOnlineDataState.collectAsState()
        } else {
            remember { androidx.compose.runtime.mutableStateOf(true) }
        }
        val isNetworkOnline by NetworkMonitor.isOnline.collectAsState()
        com.gratia.music.data.local.LocalAudioAvailability.isRemoteNetworkAllowed(isNetworkOnline, onlineDataEnabled)
    }

    val spec = remember(coverArtPath, fallbackUrl, coverSource, sizePx, preserveAspectRatio, isOnline) {
        ArtworkResolver.default.resolveSyncForDisplay(
            rawPathOrUrl = coverArtPath,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
            requestedPx = sizePx,
            preserveAspectRatio = preserveAspectRatio,
            isOnline = isOnline,
        )
    } ?: return null

    return remember(spec, crossfadeMs) {
        val memoryCache = context.imageLoader.memoryCache
        val targetMemKey = MemoryCache.Key(spec.memoryCacheKey)
        val previewKey = if (memoryCache?.get(targetMemKey) != null) {
            null
        } else {
            ArtworkQuality.smallerBuckets(spec.bucketPx)
                .mapNotNull { b -> ArtworkUrlTransformer.bucketCacheKey(spec.rawSource, b) }
                .firstNotNullOfOrNull { k ->
                    val mk = MemoryCache.Key(k)
                    if (memoryCache?.get(mk) != null) mk else null
                }
        }

        ImageRequest.Builder(context)
            .data(spec.dataModel)
            .size(spec.bucketPx)
            .precision(coil.size.Precision.INEXACT)
            .diskCacheKey(spec.diskCacheKey)
            .memoryCacheKey(targetMemKey)
            .apply {
                if (previewKey != null) {
                    placeholderMemoryCacheKey(previewKey)
                }
                if (preserveAspectRatio) {
                    setParameter(ArtworkResolutionInterceptor.PARAM_PRESERVE_ASPECT, true, memoryCacheKey = null)
                }
                if (crossfadeMs > 0) crossfade(crossfadeMs) else crossfade(false)
            }
            .build()
    }
}

/**
 * Non-blocking background prefetcher for current Expanded Player & next queue covers.
 * Automatically cancels superseded prefetch tasks during rapid skipping.
 */
object ArtworkPrefetcher {
    private val activeExpanded = AtomicReference<Disposable?>(null)
    private val activeNext = AtomicReference<Disposable?>(null)

    fun prefetchExpanded(
        context: Context,
        coverArtPath: String?,
        fallbackUrl: String? = null,
        coverSource: String? = null,
    ) {
        enqueueBucket(
            context = context,
            coverArtPath = coverArtPath,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
            targetPx = ArtworkRequestSize.EXPANDED.sizePx,
            slot = activeExpanded,
        )
    }

    fun prefetchNext(
        context: Context,
        coverArtPath: String?,
        fallbackUrl: String? = null,
        coverSource: String? = null,
    ) {
        enqueueBucket(
            context = context,
            coverArtPath = coverArtPath,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
            targetPx = ArtworkRequestSize.MEDIUM.sizePx,
            slot = activeNext,
        )
    }

    private fun enqueueBucket(
        context: Context,
        coverArtPath: String?,
        fallbackUrl: String?,
        coverSource: String?,
        targetPx: Int,
        slot: AtomicReference<Disposable?>,
    ) {
        val spec = ArtworkResolver.default.resolveSyncForDisplay(
            rawPathOrUrl = coverArtPath,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
            requestedPx = targetPx,
            isOnline = NetworkMonitor.isOnline.value,
        ) ?: return

        val request = ImageRequest.Builder(context)
            .data(spec.dataModel)
            .size(spec.bucketPx)
            .precision(coil.size.Precision.INEXACT)
            .diskCacheKey(spec.diskCacheKey)
            .memoryCacheKey(MemoryCache.Key(spec.memoryCacheKey))
            .build()
        val disposable = runCatching { Coil.imageLoader(context).enqueue(request) }.getOrNull()
        slot.getAndSet(disposable)?.dispose()
    }
}
