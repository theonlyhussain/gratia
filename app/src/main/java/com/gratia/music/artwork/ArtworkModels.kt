/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

/**
 * Canonical source of a resolved artwork asset.
 */
enum class ArtworkSource {
    LOCAL_EMBEDDED,
    USER_CUSTOM,
    YOUTUBE_MUSIC,
    DEEZER,
    FALLBACK_CACHED,
}

/**
 * Media domain entity represented by an artwork request.
 */
enum class ArtworkEntityType {
    TRACK,
    ALBUM,
    ARTIST,
    PLAYLIST,
}

/**
 * Standard CDN-aligned resolution buckets.
 *
 * Using fixed discrete buckets matches CDN edge caches (preventing HTTP 429
 * throttling on arbitrary pixel sizes) and allows Coil memory/disk keys to isolate
 * preview thumbnails from high-resolution player covers.
 */
enum class ArtworkQuality(val maxPx: Int) {
    /** Rows, MiniPlayer, compact headers, blurred backdrops, palette extraction. */
    PREVIEW(256),

    /** Home/Library carousels, medium cards, app widget, media notifications. */
    MEDIUM(544),

    /** Expanded Player, detail page heroes, full-bleed artwork sleeves. */
    FULL(1200),

    /** Archival downloads and explicit ultra-high-resolution master requests. */
    ORIGINAL(2400);

    companion object {
        /** Ordered ascending standard buckets aligned with Google & Deezer CDNs. */
        val BUCKETS = intArrayOf(PREVIEW.maxPx, MEDIUM.maxPx, FULL.maxPx, ORIGINAL.maxPx)

        /**
         * Snaps an arbitrary pixel target to the smallest standard bucket able to
         * satisfy it cleanly without excessive memory or CDN churn.
         */
        fun snapToBucket(requestedPx: Int): Int = when {
            requestedPx <= 0 -> FULL.maxPx
            requestedPx <= PREVIEW.maxPx -> PREVIEW.maxPx
            requestedPx <= MEDIUM.maxPx -> MEDIUM.maxPx
            requestedPx <= 1440 -> FULL.maxPx
            else -> ORIGINAL.maxPx
        }

        /**
         * Buckets >= [bucketPx], ordered closest-above first (so a 256px row checks
         * 256 -> 544 -> 1200 -> 2400 and never decodes 2400px unnecessarily).
         */
        fun largerOrEqualBuckets(bucketPx: Int): List<Int> {
            val snapped = snapToBucket(bucketPx)
            return BUCKETS.filter { it >= snapped }
        }

        /**
         * Buckets strictly smaller than [bucketPx], ordered largest-first (ideal for
         * instant preview placeholders and offline downgrade fallback).
         */
        fun smallerBuckets(bucketPx: Int): List<Int> {
            val snapped = snapToBucket(bucketPx)
            return BUCKETS.filter { it < snapped }.sortedDescending()
        }
    }
}

/**
 * Normalized metadata describing an artwork lookup or display request.
 */
data class ArtworkRequestSpec(
    val entityType: ArtworkEntityType,
    val entityId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val isrc: String? = null,
    val durationMs: Long? = null,
    val rawUrl: String? = null,
    val localPath: String? = null,
    val coverSource: String? = null,
    val videoId: String? = null,
    val quality: ArtworkQuality = ArtworkQuality.FULL,
    val preserveAspectRatio: Boolean = entityType == ArtworkEntityType.ARTIST,
    val allowExternalEnrichment: Boolean = false,
)

/**
 * Scored artwork candidate proposed by a provider before final verification/caching.
 */
data class ArtworkCandidate(
    val source: ArtworkSource,
    val entityType: ArtworkEntityType,
    val url: String,
    val resolvedUrl: String = url,
    val width: Int? = null,
    val height: Int? = null,
    val isSquare: Boolean = width == null || height == null || (height > 0 && (width.toDouble() / height) in 0.85..1.15),
    val confidence: Float = 1.0f,
    val matchReason: String = "",
    val isrcMatched: Boolean = false,
    val externalAlbumId: Long? = null,
)

/**
 * Centralized output model produced by [ArtworkResolver] and [ArtworkCacheManager].
 */
data class ResolvedArtwork(
    val source: ArtworkSource,
    val entityType: ArtworkEntityType,
    val originalUrl: String?,
    val resolvedUrl: String?,
    val localCachedPath: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val format: String? = null,
    val requestedResolutionPx: Int,
    val confidence: Float,
    val isVerified: Boolean = false,
    val canonicalKey: String,
    val cacheKey: String,
    val previewUrl: String? = null,
    val previewCacheKey: String? = null,
    val fallbackUrls: List<String> = emptyList(),
    val retrievedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Compliance record for optional Priority 3 catalog providers.
 */
object AppleSearchCompliance {
    /**
     * Apple's public iTunes Search API (`itunes.apple.com/search`) enforces ~20 calls/min
     * per IP and restricts artwork assets exclusively to direct Apple Music / iTunes store
     * promotion positioned proximate to official Apple store badges and destination links.
     * Standalone offline caching / player cover decoration without Apple Store promotion
     * violates those terms, so Gratia intentionally keeps Apple Search lookup disabled.
     * TIDAL integration is likewise strictly prohibited.
     */
    const val IS_ENABLED_IN_PLAYER: Boolean = false
    const val POLICY_SUMMARY: String =
        "Disabled: iTunes Search API restricts artwork to store-badge-linked promotional pages and caps at ~20 req/min."
}
