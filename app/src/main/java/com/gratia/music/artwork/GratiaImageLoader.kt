/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Coil pipeline architecture informed by Metrolist and BitChord artwork caching
 * and YouTube thumbnail fallback designs under GPLv3.
 */
package com.gratia.music.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.imageLoader
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Dimension
import com.gratia.music.data.network.NetworkMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Configures Gratia's singleton Coil 2 [ImageLoader] and bitmap helpers for non-Compose
 * surfaces (notifications, lock screen, app widgets, and color extraction).
 */
object GratiaImageLoader {

    private const val DISK_CACHE_DIR = "artwork_disk_cache"
    private const val DISK_CACHE_MAX_BYTES = 250L * 1024 * 1024 // 250 MB isolated artwork cache
    private const val MEMORY_CACHE_PERCENT = 0.20

    val artworkHttpClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            // Isolate artwork traffic from Innertube/StreamResolver bursts so scrolling covers
            // never starves audio stream resolution or playback chunk reads.
            maxRequests = 48
            maxRequestsPerHost = 8
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val req = chain.request()
                val nextReq = if (req.header("User-Agent").isNullOrBlank()) {
                    req.newBuilder()
                        .header("User-Agent", "GratiaMusicPlayer/1.0 (https://github.com/theonlyhussain/gratia)")
                        .build()
                } else {
                    req
                }
                chain.proceed(nextReq)
            }
            .build()
    }

    fun build(context: Context): ImageLoader {
        val appContext = context.applicationContext
        lateinit var loader: ImageLoader
        loader = ImageLoader.Builder(appContext)
            .okHttpClient { artworkHttpClient }
            // Ignore short/volatile upstream Cache-Control headers so high-res artwork stays
            // reliably cached on disk for instant offline & cross-screen reuse.
            .respectCacheHeaders(false)
            .crossfade(true)
            .memoryCache {
                MemoryCache.Builder(appContext)
                    .maxSizePercent(MEMORY_CACHE_PERCENT)
                    .strongReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(appContext.cacheDir, DISK_CACHE_DIR))
                    .maxSizeBytes(DISK_CACHE_MAX_BYTES)
                    .build()
            }
            .components {
                add(ArtworkResolutionInterceptor(imageLoaderProvider = { loader }))
            }
            .build()
        return loader
    }

    @OptIn(ExperimentalCoilApi::class)
    suspend fun hasCachedBucket(context: Context, rawUrl: String, bucketPx: Int): Boolean {
        val snapped = ArtworkQuality.snapToBucket(bucketPx)
        val loader = context.imageLoader
        for (candidateBucket in ArtworkQuality.largerOrEqualBuckets(snapped)) {
            val key = ArtworkUrlTransformer.bucketCacheKey(rawUrl, candidateBucket) ?: continue
            if (loader.memoryCache?.get(MemoryCache.Key(key)) != null) return true
            val onDisk = withContext(Dispatchers.IO) {
                runCatching { loader.diskCache?.openSnapshot(key)?.use { true } == true }.getOrDefault(false)
            }
            if (onDisk) return true
        }
        return false
    }
}

/**
 * Coil 2 [Interceptor] enforcing resolution-aware CDN bucket routing, zero cache poisoning,
 * higher-bucket cache reuse, in-flight request coalescing, failure retry backoff,
 * `i.ytimg.com` fallback recovery, and offline thumbnail downgrade display without
 * overwriting high-resolution disk entries.
 */
@OptIn(ExperimentalCoilApi::class)
class ArtworkResolutionInterceptor(
    private val imageLoaderProvider: () -> ImageLoader,
    private val isOnlineProvider: () -> Boolean = { NetworkMonitor.isOnline.value },
    private val clockMsProvider: () -> Long = { System.currentTimeMillis() },
    private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
) : Interceptor {

    private val stripedLocks = Array(64) { Mutex() }
    private val failedCooldownUntil = ConcurrentHashMap<String, Long>()

    private fun lockForKey(key: String): Mutex =
        stripedLocks[(key.hashCode() and 0x7FFFFFFF) % stripedLocks.size]

    fun clearFailureCooldowns() {
        failedCooldownUntil.clear()
    }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (request.parameters.value<Boolean>(PARAM_INTERNAL_PASS) == true) {
            return chain.proceed(request)
        }

        val rawUrl = extractRemoteUrl(request.data) ?: return chain.proceed(request)
        val requestedPx = resolveTargetPixels(chain)
        val bucketPx = ArtworkQuality.snapToBucket(requestedPx)
        val canonical = ArtworkUrlTransformer.canonicalIdentity(rawUrl) ?: rawUrl
        val targetCacheKey = ArtworkUrlTransformer.bucketCacheKey(rawUrl, bucketPx) ?: "$canonical#b$bucketPx"
        val preserveAspect = request.parameters.value<Boolean>(PARAM_PRESERVE_ASPECT) == true
        val online = isOnlineProvider()

        val loader = imageLoaderProvider()

        // 1. Check exact and larger cached buckets (>= bucketPx) before touching the network.
        // Note: Smaller buckets (< bucketPx) are NEVER matched here unless we fall back offline.
        tryCachedBuckets(chain, request, loader, rawUrl, bucketPx, preserveAspect, online)?.let {
            return it
        }

        // Coalesce concurrent identical network requests under a striped per-key Mutex
        // so simultaneous preload + visible tile draws result in a single HTTP transfer.
        return lockForKey(targetCacheKey).withLock {
            // Re-check caches now that any sibling request in flight has populated them.
            tryCachedBuckets(chain, request, loader, rawUrl, bucketPx, preserveAspect, online)?.let {
                return@withLock it
            }

            // Bounded failure cooldown: do not hammer a temporarily failing URL on every scroll/recomposition.
            val now = clockMsProvider()
            val blockedUntil = failedCooldownUntil[targetCacheKey]
            val networkBypassCooldown = !request.networkCachePolicy.readEnabled || !request.diskCachePolicy.writeEnabled
            if (blockedUntil != null && now < blockedUntil && !networkBypassCooldown) {
                trySmallerFallback(chain, request, loader, rawUrl, bucketPx, preserveAspect)?.let {
                    return@withLock it
                }
                return@withLock ErrorResult(
                    drawable = request.error,
                    request = request,
                    throwable = java.io.IOException("Artwork request in backoff cooldown"),
                )
            }

            // 2. Fetch primary bucketed URL (or walk `i.ytimg.com` fallback ladder when failing),
            // and fall back to the unmodified upstream URL if CDN transformation fails.
            val primaryCandidates = if (ArtworkUrlTransformer.isYoutubeThumbnailUrl(rawUrl)) {
                ArtworkUrlTransformer.youtubeThumbnailCandidates(rawUrl, bucketPx)
            } else {
                val transformed = ArtworkUrlTransformer.transformForBucket(rawUrl, bucketPx, preserveAspect) ?: rawUrl
                if (transformed == rawUrl) listOf(rawUrl) else listOf(transformed, rawUrl)
            }

            var lastResult: ImageResult? = null
            if (online || !request.networkCachePolicy.readEnabled) {
                for (candidateUrl in primaryCandidates) {
                    val networkReq = request.newBuilder()
                        .data(candidateUrl)
                        .memoryCacheKey(MemoryCache.Key(targetCacheKey))
                        .diskCacheKey(targetCacheKey)
                        .setParameter(PARAM_INTERNAL_PASS, true, memoryCacheKey = null)
                        .build()

                    val res = chain.proceed(networkReq)
                    if (res is SuccessResult) {
                        if (isTinyYoutubePlaceholder(res, candidateUrl)) {
                            withContext(Dispatchers.IO) {
                                runCatching { loader.diskCache?.remove(targetCacheKey) }
                            }
                            loader.memoryCache?.remove(MemoryCache.Key(targetCacheKey))
                            lastResult = res
                            continue
                        }
                        failedCooldownUntil.remove(targetCacheKey)
                        return@withLock res
                    }
                    lastResult = res
                }

                if (online && lastResult is ErrorResult) {
                    failedCooldownUntil[targetCacheKey] = clockMsProvider() + failureCooldownMs
                }
            }

            // 3. Offline / network-failure graceful fallback: check smaller cached buckets read-only.
            // Never writes the small bitmap into targetCacheKey.
            trySmallerFallback(chain, request, loader, rawUrl, bucketPx, preserveAspect)?.let {
                return@withLock it
            }

            lastResult ?: chain.proceed(
                request.newBuilder()
                    .memoryCacheKey(MemoryCache.Key(targetCacheKey))
                    .diskCacheKey(targetCacheKey)
                    .setParameter(PARAM_INTERNAL_PASS, true, memoryCacheKey = null)
                    .build()
            )
        }
    }

    private suspend fun tryCachedBuckets(
        chain: Interceptor.Chain,
        request: ImageRequest,
        loader: ImageLoader,
        rawUrl: String,
        bucketPx: Int,
        preserveAspect: Boolean,
        online: Boolean,
    ): ImageResult? {
        if (!request.memoryCachePolicy.readEnabled && !request.diskCachePolicy.readEnabled) return null
        val reusableBuckets = ArtworkQuality.largerOrEqualBuckets(bucketPx)
        for (candidateBucket in reusableBuckets) {
            val candKey = ArtworkUrlTransformer.bucketCacheKey(rawUrl, candidateBucket) ?: continue
            val inMemory = request.memoryCachePolicy.readEnabled &&
                loader.memoryCache?.get(MemoryCache.Key(candKey)) != null
            val onDisk = !inMemory && request.diskCachePolicy.readEnabled &&
                hasDiskSnapshot(loader, candKey)

            if (inMemory || onDisk) {
                val cachedUrl = ArtworkUrlTransformer.transformForBucket(rawUrl, candidateBucket, preserveAspect)
                    ?: rawUrl
                val cacheHitRequest = request.newBuilder()
                    .data(cachedUrl)
                    .memoryCacheKey(MemoryCache.Key(candKey))
                    .diskCacheKey(candKey)
                    .networkCachePolicy(CachePolicy.DISABLED)
                    .setParameter(PARAM_INTERNAL_PASS, true, memoryCacheKey = null)
                    .build()

                val cachedResult = chain.proceed(cacheHitRequest)
                if (cachedResult is SuccessResult) {
                    if (!isStaleLowResHit(cachedResult, rawUrl, bucketPx, online)) {
                        return cachedResult
                    }
                    withContext(Dispatchers.IO) {
                        runCatching { loader.diskCache?.remove(candKey) }
                    }
                    loader.memoryCache?.remove(MemoryCache.Key(candKey))
                    break
                }
            }
        }
        return null
    }

    private suspend fun trySmallerFallback(
        chain: Interceptor.Chain,
        request: ImageRequest,
        loader: ImageLoader,
        rawUrl: String,
        bucketPx: Int,
        preserveAspect: Boolean,
    ): ImageResult? {
        if (!request.diskCachePolicy.readEnabled && !request.memoryCachePolicy.readEnabled) return null
        for (smallerBucket in ArtworkQuality.smallerBuckets(bucketPx)) {
            val smallerKey = ArtworkUrlTransformer.bucketCacheKey(rawUrl, smallerBucket) ?: continue
            val inMem = request.memoryCachePolicy.readEnabled &&
                loader.memoryCache?.get(MemoryCache.Key(smallerKey)) != null
            val onDisk = !inMem && request.diskCachePolicy.readEnabled &&
                hasDiskSnapshot(loader, smallerKey)
            if (!inMem && !onDisk) continue

            val smallerUrl = ArtworkUrlTransformer.transformForBucket(rawUrl, smallerBucket, preserveAspect)
                ?: rawUrl
            val fallbackReq = request.newBuilder()
                .data(smallerUrl)
                .precision(coil.size.Precision.INEXACT)
                .memoryCacheKey(MemoryCache.Key(smallerKey))
                .diskCacheKey(smallerKey)
                .diskCachePolicy(CachePolicy.READ_ONLY)
                .networkCachePolicy(CachePolicy.DISABLED)
                .setParameter(PARAM_INTERNAL_PASS, true, memoryCacheKey = null)
                .build()
            val fallbackRes = chain.proceed(fallbackReq)
            if (fallbackRes is SuccessResult) {
                return fallbackRes
            }
        }
        return null
    }

    private suspend fun hasDiskSnapshot(loader: ImageLoader, key: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                loader.diskCache?.openSnapshot(key)?.use { true } == true
            }.getOrDefault(false)
        }

    private fun extractRemoteUrl(data: Any): String? = when (data) {
        is String -> data.takeIf { ArtworkUrlTransformer.isRemoteHttpUrl(it) }
        is Uri -> data.toString().takeIf { ArtworkUrlTransformer.isRemoteHttpUrl(it) }
        else -> null
    }

    private fun resolveTargetPixels(chain: Interceptor.Chain): Int {
        val w = (chain.size.width as? Dimension.Pixels)?.px ?: 0
        val h = (chain.size.height as? Dimension.Pixels)?.px ?: 0
        val explicit = maxOf(w, h)
        return if (explicit > 0) explicit else ArtworkQuality.FULL.maxPx
    }

    private fun isStaleLowResHit(
        result: SuccessResult,
        rawUrl: String,
        requestedBucketPx: Int,
        online: Boolean,
    ): Boolean {
        if (!online) return false
        if (requestedBucketPx < ArtworkQuality.FULL.maxPx) return false
        if (result.dataSource == DataSource.NETWORK) return false
        if (!ArtworkUrlTransformer.isGoogleImageUrl(rawUrl) && !ArtworkUrlTransformer.isDeezerImageUrl(rawUrl)) {
            return false
        }
        val bmp = (result.drawable as? BitmapDrawable)?.bitmap ?: return false
        val actualMax = maxOf(bmp.width, bmp.height)
        return actualMax in 1..399
    }

    private fun isTinyYoutubePlaceholder(result: SuccessResult, url: String): Boolean {
        if (!ArtworkUrlTransformer.isYoutubeThumbnailUrl(url)) return false
        if (url.contains("mqdefault")) return false
        val bmp = (result.drawable as? BitmapDrawable)?.bitmap ?: return false
        return bmp.width in 1..120
    }

    companion object {
        const val PARAM_INTERNAL_PASS = "gratia_internal_pass"
        const val PARAM_PRESERVE_ASPECT = "gratia_preserve_aspect"
        const val DEFAULT_FAILURE_COOLDOWN_MS = 120_000L
    }
}

/**
 * Decodes or fetches bounded [Bitmap] artwork for Media3 notifications, lockscreen controls,
 * widgets, and palette extraction using the shared Coil [ImageLoader] & local cache.
 */
object ArtworkBitmapFetcher {

    suspend fun loadBitmap(
        context: Context,
        source: String?,
        fallbackUrl: String? = null,
        coverSource: String? = null,
        maxSizePx: Int = ArtworkQuality.MEDIUM.maxPx,
        allowHardware: Boolean = false,
        timeoutMs: Long = 4_000L,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val display = ArtworkResolver.default.resolveSyncForDisplay(
            rawPathOrUrl = source,
            fallbackUrl = fallbackUrl,
            coverSource = coverSource,
            requestedPx = maxSizePx,
            isOnline = NetworkMonitor.isOnline.value,
        ) ?: return@withContext null

        val dataModel = display.dataModel
        if (dataModel is File && dataModel.isFile && dataModel.length() > 0L) {
            decodeBoundedFile(dataModel, maxSizePx)?.let { return@withContext it }
        }

        withTimeoutOrNull(timeoutMs) {
            val req = ImageRequest.Builder(context)
                .data(dataModel)
                .size(display.bucketPx)
                .precision(coil.size.Precision.INEXACT)
                .diskCacheKey(display.diskCacheKey)
                .memoryCacheKey(display.memoryCacheKey)
                .allowHardware(allowHardware)
                .build()
            val result = context.imageLoader.execute(req)
            if (result is SuccessResult) {
                (result.drawable as? BitmapDrawable)?.bitmap?.let { ensureSoftwareCopyIfNeeded(it, allowHardware) }
            } else {
                null
            }
        }
    }

    private fun ensureSoftwareCopyIfNeeded(bitmap: Bitmap, allowHardware: Boolean): Bitmap {
        if (allowHardware) return bitmap
        if (bitmap.config == Bitmap.Config.HARDWARE) {
            return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        return bitmap
    }

    private fun decodeBoundedFile(file: File, maxPx: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sampleSize = 1
            while (maxOf(opts.outWidth / sampleSize, opts.outHeight / sampleSize) > maxPx * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Media3 [androidx.media3.common.util.BitmapLoader] backed by Gratia's shared Coil
 * [ImageLoader] and artwork cache so notification and lockscreen artwork benefit from
 * bucketed upgrades, offline cache hits, and `i.ytimg.com` fallback recovery without
 * opening duplicate HTTP pools or blocking playback startup.
 */
@androidx.media3.common.util.UnstableApi
class CoilMediaBitmapLoader(
    context: Context,
) : androidx.media3.common.util.BitmapLoader {

    private val appContext = context.applicationContext
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
    )

    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/", ignoreCase = true)

    override fun decodeBitmap(data: ByteArray): com.google.common.util.concurrent.ListenableFuture<Bitmap> {
        val future = com.google.common.util.concurrent.SettableFuture.create<Bitmap>()
        scope.launch {
            try {
                val bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
                if (bmp != null) {
                    future.set(bmp)
                } else {
                    future.setException(IllegalStateException("Could not decode bitmap bytes"))
                }
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        return future
    }

    override fun loadBitmap(uri: Uri): com.google.common.util.concurrent.ListenableFuture<Bitmap> {
        val future = com.google.common.util.concurrent.SettableFuture.create<Bitmap>()
        scope.launch {
            try {
                val bmp = ArtworkBitmapFetcher.loadBitmap(
                    context = appContext,
                    source = uri.toString(),
                    maxSizePx = ArtworkQuality.MEDIUM.maxPx,
                    allowHardware = false,
                    timeoutMs = 5_000L,
                )
                if (bmp != null) {
                    future.set(bmp)
                } else {
                    future.setException(IllegalStateException("Failed to load notification artwork: $uri"))
                }
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        return future
    }
}
