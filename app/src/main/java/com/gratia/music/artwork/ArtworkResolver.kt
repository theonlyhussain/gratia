/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

import android.content.Context
import android.net.Uri
import android.util.Log
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Central coordinator for artwork resolution, provider priority routing, request
 * deduplication, non-blocking UI surface selection, and high-res archival repairs.
 *
 * Provider Priority:
 * 1. User Custom Cover / Local Embedded File
 * 2. YouTube Music CDN (`googleusercontent.com` / `ggpht.com` bucketed, or `i.ytimg.com` ladder)
 * 3. Deezer Public API (ISRC exact match -> scored `limit=10` matching)
 *
 * Note: Apple iTunes Search API is intentionally excluded under [AppleSearchCompliance],
 * and TIDAL is strictly never used.
 */
class ArtworkResolver(
    val cacheManager: ArtworkCacheManager = ArtworkCacheManager(),
    private val deezerProvider: DeezerArtworkProvider = DeezerArtworkProvider(),
) {
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ResolvedArtwork?>>()
    private val remoteGate = Semaphore(4)

    /**
     * Synchronously computes UI display source + resolution-isolated cache keys without
     * performing network calls or stalling composition/playback.
     */
    fun resolveSyncForDisplay(
        rawPathOrUrl: String?,
        fallbackUrl: String? = null,
        coverSource: String? = null,
        requestedPx: Int = ArtworkQuality.FULL.maxPx,
        preserveAspectRatio: Boolean = false,
        isOnline: Boolean = true,
    ): DisplayArtworkSpec? {
        val bucketPx = ArtworkQuality.snapToBucket(requestedPx)

        // If a previous beta downloaded a 120px local JPEG over a valid high-res artworkUrl,
        // prefer the online artworkUrl so ExpandedPlayer isn't stuck blurry!
        val primary = pickEffectiveRawSource(
            coverArtPath = rawPathOrUrl,
            artworkUrl = fallbackUrl,
            coverSource = coverSource,
            requestedBucketPx = bucketPx,
            isOnline = isOnline,
        ) ?: return null

        val dataModel: Any = when {
            ArtworkUrlTransformer.isRemoteHttpUrl(primary) ->
                ArtworkUrlTransformer.transformForBucket(
                    rawUrl = primary,
                    bucketPx = bucketPx,
                    preserveAspectRatio = preserveAspectRatio,
                ) ?: primary
            primary.startsWith("/") -> File(primary)
            primary.startsWith("file://", ignoreCase = true) ->
                Uri.parse(primary).path?.let(::File) ?: primary
            else -> primary
        }

        val canonical = ArtworkUrlTransformer.canonicalIdentity(primary) ?: primary
        val diskKey = ArtworkUrlTransformer.bucketCacheKey(primary, bucketPx) ?: "$canonical#b$bucketPx"
        val previewBucket = ArtworkQuality.smallerBuckets(bucketPx).firstOrNull()
        val previewKey = previewBucket?.let { ArtworkUrlTransformer.bucketCacheKey(primary, it) }

        return DisplayArtworkSpec(
            dataModel = dataModel,
            canonicalKey = canonical,
            bucketPx = bucketPx,
            diskCacheKey = diskKey,
            memoryCacheKey = diskKey,
            previewMemoryCacheKey = previewKey,
            rawSource = primary,
        )
    }

    /**
     * Picks the crispest available source for a [SongEntity] for UI rendering at [requestedPx].
     */
    fun bestDisplayModelForSong(
        song: SongEntity?,
        requestedPx: Int = ArtworkQuality.FULL.maxPx,
        isOnline: Boolean = true,
    ): DisplayArtworkSpec? {
        if (song == null) return null
        return resolveSyncForDisplay(
            rawPathOrUrl = song.coverArtPath,
            fallbackUrl = song.artworkUrl,
            coverSource = song.coverSource,
            requestedPx = requestedPx,
            preserveAspectRatio = false,
            isOnline = isOnline,
        )
    }

    /**
     * Resolves artwork asynchronously with deduplication, bounded concurrency, and timeouts.
     */
    suspend fun resolve(spec: ArtworkRequestSpec): ResolvedArtwork? {
        val bucketPx = spec.quality.maxPx
        val entityKey = spec.entityId?.takeIf { it.isNotBlank() }
            ?: ArtworkUrlTransformer.canonicalIdentity(spec.rawUrl ?: spec.localPath)
            ?: "${spec.entityType.name}:${spec.title.orEmpty()}:${spec.artist.orEmpty()}"
        val dedupeKey = "$entityKey#b$bucketPx"

        cacheManager.getCachedResolved(dedupeKey)?.let { return it }

        val existingDeferred = inFlight[dedupeKey]
        if (existingDeferred != null) {
            return existingDeferred.await()
        }

        val deferred = CompletableDeferred<ResolvedArtwork?>()
        val raceWinner = inFlight.putIfAbsent(dedupeKey, deferred)
        if (raceWinner != null) {
            return raceWinner.await()
        }

        return try {
            val result = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                executeResolution(spec, bucketPx)
            }
            if (result != null) {
                cacheManager.putCachedResolved(result, aliasKey = dedupeKey)
            }
            deferred.complete(result)
            result
        } catch (e: CancellationException) {
            deferred.cancel(e)
            throw e
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Artwork resolve failed for $dedupeKey: ${e.message}") }
            deferred.complete(null)
            null
        } finally {
            inFlight.remove(dedupeKey, deferred)
        }
    }

    private suspend fun executeResolution(
        spec: ArtworkRequestSpec,
        bucketPx: Int,
    ): ResolvedArtwork? = withContext(Dispatchers.IO) {
        // Priority 1a: Protected user custom cover or local high-res file
        val localFile = LocalArtworkProvider.resolveReadableFile(spec.localPath)
        if (localFile != null) {
            val dims = cacheManager.getCachedOrProbeLocalDimensions(localFile.absolutePath)
            val maxDim = dims?.let { maxOf(it.first, it.second) } ?: 0
            val isProtected = LocalArtworkProvider.isProtectedCustomSource(spec.coverSource)
            val isGoodLocal = isProtected || spec.coverSource != "downloaded_artwork" || maxDim >= ArtworkCacheManager.MIN_ACCEPTABLE_HIGH_RES_PX
            if (isGoodLocal && dims != null) {
                val canonical = localFile.absolutePath
                val source = if (isProtected) ArtworkSource.USER_CUSTOM else ArtworkSource.LOCAL_EMBEDDED
                return@withContext ResolvedArtwork(
                    source = source,
                    entityType = spec.entityType,
                    originalUrl = localFile.absolutePath,
                    resolvedUrl = localFile.absolutePath,
                    localCachedPath = localFile.absolutePath,
                    width = dims.first,
                    height = dims.second,
                    format = localFile.extension.lowercase().ifBlank { "jpg" },
                    requestedResolutionPx = bucketPx,
                    confidence = 1.0f,
                    isVerified = true,
                    canonicalKey = canonical,
                    cacheKey = "$canonical#b$bucketPx",
                )
            }
        }

        // Priority 1b: YouTube Music primary artwork / upgrade / i.ytimg ladder
        val ytmCandidates = YouTubeMusicArtworkProvider.resolveCandidates(spec)
        if (ytmCandidates.isNotEmpty()) {
            val best = ytmCandidates.first()
            val canonical = ArtworkUrlTransformer.canonicalIdentity(best.url) ?: best.resolvedUrl
            val cacheKey = ArtworkUrlTransformer.bucketCacheKey(best.url, bucketPx) ?: "$canonical#b$bucketPx"
            return@withContext ResolvedArtwork(
                source = ArtworkSource.YOUTUBE_MUSIC,
                entityType = spec.entityType,
                originalUrl = best.url,
                resolvedUrl = best.resolvedUrl,
                width = best.width,
                height = best.height,
                requestedResolutionPx = bucketPx,
                confidence = best.confidence,
                isVerified = ArtworkUrlTransformer.isGoogleImageUrl(best.resolvedUrl),
                canonicalKey = canonical,
                cacheKey = cacheKey,
                previewUrl = ArtworkUrlTransformer.transformForBucket(best.url, ArtworkQuality.PREVIEW.maxPx, spec.preserveAspectRatio),
                previewCacheKey = ArtworkUrlTransformer.bucketCacheKey(best.url, ArtworkQuality.PREVIEW.maxPx),
                fallbackUrls = ytmCandidates.drop(1).map { it.resolvedUrl },
            )
        }

        // Priority 2: Deezer external catalog fallback (ISRC / strict scored match)
        if (spec.allowExternalEnrichment) {
            val deezerCandidates = remoteGate.withPermit {
                deezerProvider.resolveCandidates(spec)
            }
            val best = deezerCandidates.firstOrNull()
            if (best != null) {
                val canonical = ArtworkUrlTransformer.canonicalIdentity(best.url) ?: best.resolvedUrl
                val cacheKey = ArtworkUrlTransformer.bucketCacheKey(best.url, bucketPx) ?: "$canonical#b$bucketPx"
                return@withContext ResolvedArtwork(
                    source = ArtworkSource.DEEZER,
                    entityType = spec.entityType,
                    originalUrl = best.url,
                    resolvedUrl = best.resolvedUrl,
                    width = best.width,
                    height = best.height,
                    format = "jpg",
                    requestedResolutionPx = bucketPx,
                    confidence = best.confidence,
                    isVerified = true,
                    canonicalKey = canonical,
                    cacheKey = cacheKey,
                    previewUrl = ArtworkUrlTransformer.transformForBucket(best.url, ArtworkQuality.PREVIEW.maxPx),
                    previewCacheKey = ArtworkUrlTransformer.bucketCacheKey(best.url, ArtworkQuality.PREVIEW.maxPx),
                )
            }
        }

        null
    }

    /**
     * Repairs a legacy downloaded track cover if its local file on disk is tiny (< 400px)
     * while the track has a remote high-res `artworkUrl`.
     */
    suspend fun repairLowResDownloadedCover(
        context: Context,
        song: SongEntity,
    ): File? = withContext(Dispatchers.IO) {
        if (song.coverSource != "downloaded_artwork") return@withContext null
        val dims = cacheManager.getCachedOrProbeLocalDimensions(song.coverArtPath)
        val curMax = dims?.let { maxOf(it.first, it.second) } ?: 0
        if (curMax >= ArtworkCacheManager.MIN_ACCEPTABLE_HIGH_RES_PX) return@withContext null

        val candidateUrls = ArtworkCacheManager.archivalDownloadUrlsForSong(song)
        if (candidateUrls.isEmpty()) return@withContext null

        remoteGate.withPermit {
            val saved = cacheManager.downloadHighestCandidate(
                coversDir = ArtworkCacheManager.coversDirectory(context),
                keyPrefix = song.id,
                candidateUrls = candidateUrls,
                minPreferredWidth = ArtworkCacheManager.MIN_ACCEPTABLE_HIGH_RES_PX,
            )
            saved?.file
        }
    }

    private fun pickEffectiveRawSource(
        coverArtPath: String?,
        artworkUrl: String?,
        coverSource: String?,
        requestedBucketPx: Int,
        isOnline: Boolean,
    ): String? {
        if (LocalArtworkProvider.isProtectedCustomSource(coverSource) && !coverArtPath.isNullOrBlank()) {
            return coverArtPath
        }
        if (coverArtPath.isNullOrBlank()) return artworkUrl

        // On large displays, avoid rendering an old known 120px downloaded JPEG if remote high-res is available online
        if (isOnline &&
            requestedBucketPx >= ArtworkQuality.MEDIUM.maxPx &&
            !artworkUrl.isNullOrBlank() &&
            ArtworkUrlTransformer.isRemoteHttpUrl(artworkUrl) &&
            cacheManager.isKnownLowResLocalDownload(coverArtPath, coverSource)
        ) {
            return artworkUrl
        }
        return coverArtPath
    }

    data class DisplayArtworkSpec(
        val dataModel: Any,
        val canonicalKey: String,
        val bucketPx: Int,
        val diskCacheKey: String,
        val memoryCacheKey: String,
        val previewMemoryCacheKey: String?,
        val rawSource: String,
    )

    companion object {
        private const val TAG = "ArtworkResolver"
        private const val RESOLVE_TIMEOUT_MS = 8_000L

        /**
         * Process-wide default resolver shared by UI components, workers, and services.
         */
        val default: ArtworkResolver by lazy { ArtworkResolver() }
    }
}
