/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * URL canonicalization and bucketed CDN sizing informed by Metrolist and BitChord
 * artwork handling patterns under GPLv3.
 */
package com.gratia.music.artwork

import java.net.URI
import java.util.Locale

/**
 * Stateless, pure-JVM artwork URL canonicalizer, bucketed CDN transformer,
 * video thumbnail ladder generator, and cache-key builder.
 *
 * Guarantees:
 * - Size tokens on `googleusercontent.com` / `ggpht.com` are snapped to discrete
 *   CDN buckets (`256`, `544`, `1200`, `2400`) instead of arbitrary pixel values.
 * - Non-square aspect ratios (e.g. wide artist banners) are preserved when requested
 *   or when the URL explicitly encodes a wide banner aspect ratio.
 * - `i.ytimg.com` / `img.youtube.com` thumbnails expose an ordered fallback ladder
 *   (`maxresdefault -> hq720 -> sddefault -> hqdefault -> mqdefault`).
 * - Coil cache keys incorporate the snapped size bucket so small thumbnail fetches
 *   (`#b256`) can never poison high-resolution player disk/memory cache slots (`#b1200`).
 */
object ArtworkUrlTransformer {

    private val GOOGLE_HOSTS = listOf("googleusercontent.com", "ggpht.com")
    private val YOUTUBE_THUMB_HOSTS = listOf("i.ytimg.com", "img.youtube.com", "i9.ytimg.com")
    private val DEEZER_HOSTS = listOf("dzcdn.net")

    private val GOOGLE_WH_REGEX = Regex("""=w(\d+)-h(\d+)([^?#]*)""")
    private val GOOGLE_S_REGEX = Regex("""=s(\d+)([^?#]*)""")
    private val YOUTUBE_PATH_REGEX = Regex("""/(vi(?:_webp)?)/([A-Za-z0-9_-]{6,})/([^/?#]+)(\.[a-zA-Z0-9]+)?""")
    private val DEEZER_DIM_REGEX = Regex("""/(cover|artist|album|playlist)/([^/]*)/(\d+)x(\d+)([^/?#]*)""")

    private val YTIMG_LADDER_HIGH = listOf(
        "maxresdefault.jpg",
        "hq720.jpg",
        "sddefault.jpg",
        "hqdefault.jpg",
        "mqdefault.jpg",
    )

    private val YTIMG_LADDER_MEDIUM = listOf(
        "sddefault.jpg",
        "hqdefault.jpg",
        "mqdefault.jpg",
    )

    private val YTIMG_LADDER_SMALL = listOf(
        "hqdefault.jpg",
        "mqdefault.jpg",
    )

    fun isRemoteHttpUrl(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val trimmed = value.trim()
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    fun isLocalPathOrContentUri(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val trimmed = value.trim()
        return trimmed.startsWith("/") ||
            trimmed.startsWith("file:", ignoreCase = true) ||
            trimmed.startsWith("content:", ignoreCase = true)
    }

    fun isGoogleImageUrl(url: String?): Boolean = matchesAnyHost(url, GOOGLE_HOSTS)

    fun isYoutubeThumbnailUrl(url: String?): Boolean = matchesAnyHost(url, YOUTUBE_THUMB_HOSTS)

    fun isDeezerImageUrl(url: String?): Boolean = matchesAnyHost(url, DEEZER_HOSTS)

    private fun matchesAnyHost(url: String?, suffixes: List<String>): Boolean {
        val host = extractHost(url) ?: return false
        return suffixes.any { suffix -> host == suffix || host.endsWith(".$suffix") }
    }

    private fun extractHost(url: String?): String? {
        if (!isRemoteHttpUrl(url)) return null
        return try {
            URI(url!!.trim()).host?.lowercase(Locale.ROOT)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses explicit pixel dimensions baked into a Google CDN or Deezer URL when present.
     */
    fun parseDimensions(url: String?): Pair<Int, Int>? {
        if (url.isNullOrBlank()) return null
        if (isGoogleImageUrl(url)) {
            val wh = GOOGLE_WH_REGEX.find(url)
            if (wh != null) {
                val w = wh.groupValues[1].toIntOrNull()
                val h = wh.groupValues[2].toIntOrNull()
                if (w != null && h != null && w > 0 && h > 0) return w to h
            }
            val s = GOOGLE_S_REGEX.find(url)
            if (s != null) {
                val dim = s.groupValues[1].toIntOrNull()
                if (dim != null && dim > 0) return dim to dim
            }
        }
        if (isDeezerImageUrl(url)) {
            val dm = DEEZER_DIM_REGEX.find(url)
            if (dm != null) {
                val w = dm.groupValues[3].toIntOrNull()
                val h = dm.groupValues[4].toIntOrNull()
                if (w != null && h != null && w > 0 && h > 0) return w to h
            }
        }
        return null
    }

    /**
     * Rewrites a URL to target a standard resolution bucket without cache poisoning.
     *
     * Use this when issuing display requests tuned to a component's size bucket.
     */
    fun transformForBucket(
        rawUrl: String?,
        bucketPx: Int,
        preserveAspectRatio: Boolean = false,
    ): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val target = ArtworkQuality.snapToBucket(bucketPx)
        return when {
            isGoogleImageUrl(trimmed) -> transformGoogleUrl(trimmed, target, preserveAspectRatio)
            isYoutubeThumbnailUrl(trimmed) -> selectYoutubeThumbnailUrl(trimmed, target)
            isDeezerImageUrl(trimmed) -> transformDeezerUrl(trimmed, target)
            else -> trimmed
        }
    }

    /**
     * Upgrade-only transformation: raises undersized CDN URLs to at least the snapped
     * bucket for [requestedPx], without downgrading URLs whose explicit token is already
     * higher (up to [ArtworkQuality.ORIGINAL]).
     */
    fun upgradeForBucket(
        rawUrl: String?,
        requestedPx: Int,
        preserveAspectRatio: Boolean = false,
    ): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val snapped = ArtworkQuality.snapToBucket(requestedPx)
        val existingMax = parseDimensions(trimmed)?.let { (w, h) -> maxOf(w, h) }
        val target = if (existingMax != null && existingMax > snapped) {
            ArtworkQuality.snapToBucket(existingMax).coerceAtMost(ArtworkQuality.ORIGINAL.maxPx)
        } else {
            snapped
        }
        return transformForBucket(trimmed, target, preserveAspectRatio)
    }

    private fun transformGoogleUrl(
        url: String,
        targetPx: Int,
        preserveAspectRatio: Boolean,
    ): String {
        val queryIndex = url.indexOf('?')
        val base = if (queryIndex >= 0) url.substring(0, queryIndex) else url
        val querySuffix = if (queryIndex >= 0) url.substring(queryIndex) else ""

        val whMatch = GOOGLE_WH_REGEX.find(base)
        if (whMatch != null) {
            val origW = whMatch.groupValues[1].toIntOrNull() ?: targetPx
            val origH = whMatch.groupValues[2].toIntOrNull() ?: targetPx
            val tail = sanitizeGoogleTail(whMatch.groupValues[3], preserveCrop = preserveAspectRatio)
            val (newW, newH) = computeTargetDims(origW, origH, targetPx, preserveAspectRatio)
            val prefix = base.substring(0, whMatch.range.first)
            return "${prefix}=w${newW}-h${newH}${tail}${querySuffix}"
        }

        val sMatch = GOOGLE_S_REGEX.find(base)
        if (sMatch != null) {
            val tail = sanitizeGoogleTail(sMatch.groupValues[2], preserveCrop = preserveAspectRatio)
            val prefix = base.substring(0, sMatch.range.first)
            return "${prefix}=s${targetPx}${tail}${querySuffix}"
        }

        // Bare googleusercontent URLs without any `=` parameter accept `=wN-hN-l90-rj`.
        val lastSlash = base.lastIndexOf('/')
        val equalsInLastSegment = if (lastSlash >= 0) base.indexOf('=', lastSlash) else -1
        return if (equalsInLastSegment < 0) {
            if (preserveAspectRatio) {
                "${base}=s${targetPx}${querySuffix}"
            } else {
                "${base}=w${targetPx}-h${targetPx}-l90-rj${querySuffix}"
            }
        } else {
            // URL has custom flags after `=` without explicit w/h/s dimensions; append dimensions cleanly.
            val beforeEq = base.substring(0, equalsInLastSegment)
            val existingFlags = sanitizeGoogleTail(base.substring(equalsInLastSegment + 1), preserveCrop = preserveAspectRatio)
            val flagSuffix = if (existingFlags.isBlank()) "-l90-rj" else "-$existingFlags"
            "${beforeEq}=w${targetPx}-h${targetPx}${flagSuffix}${querySuffix}"
        }
    }

    private fun computeTargetDims(
        origW: Int,
        origH: Int,
        targetPx: Int,
        preserveAspectRatio: Boolean,
    ): Pair<Int, Int> {
        if (origW <= 0 || origH <= 0) return targetPx to targetPx
        val aspect = origW.toDouble() / origH.toDouble()
        val isExplicitBanner = aspect !in 0.85..1.15
        if (!preserveAspectRatio && !isExplicitBanner) {
            return targetPx to targetPx
        }
        return if (origW >= origH) {
            targetPx to (targetPx * origH / origW).coerceAtLeast(1)
        } else {
            (targetPx * origW / origH).coerceAtLeast(1) to targetPx
        }
    }

    private fun sanitizeGoogleTail(rawTail: String, preserveCrop: Boolean): String {
        if (rawTail.isBlank()) return ""
        val tokens = rawTail.split('-').filter { it.isNotBlank() }
        val filtered = tokens.filterNot { token ->
            // Strip webp conversion hints when normalizing tokens cleanly
            token == "rw"
        }
        if (filtered.isEmpty()) return if (preserveCrop) "" else "-l90-rj"
        return "-" + filtered.joinToString("-")
    }

    /**
     * Extracts the YouTube video ID from an `i.ytimg.com` / `img.youtube.com` thumbnail URL.
     */
    fun extractYoutubeVideoId(url: String?): String? {
        if (!isYoutubeThumbnailUrl(url)) return null
        val path = try {
            URI(url!!.trim()).path
        } catch (_: Exception) {
            return null
        } ?: return null
        return YOUTUBE_PATH_REGEX.find(path)?.groupValues?.getOrNull(2)
    }

    /**
     * Returns an ordered list of YouTube thumbnail fallback URLs from highest appropriate
     * quality down to reliable `mqdefault.jpg`.
     */
    fun youtubeThumbnailCandidates(url: String?, bucketPx: Int): List<String> {
        if (url.isNullOrBlank()) return emptyList()
        val videoId = extractYoutubeVideoId(url) ?: return listOf(url)
        val snapped = ArtworkQuality.snapToBucket(bucketPx)
        val ladder = when {
            snapped >= ArtworkQuality.FULL.maxPx -> YTIMG_LADDER_HIGH
            snapped >= ArtworkQuality.MEDIUM.maxPx -> YTIMG_LADDER_MEDIUM
            else -> YTIMG_LADDER_SMALL
        }
        val candidates = ladder.map { variant -> "https://i.ytimg.com/vi/$videoId/$variant" }
        // Preserve original URL as final fallback only if it differs and doesn't already downgrade ladder order
        return (candidates + url.substringBefore('?')).distinct()
    }

    fun youtubeThumbnailCandidatesForVideoId(videoId: String, bucketPx: Int = ArtworkQuality.FULL.maxPx): List<String> {
        if (videoId.isBlank()) return emptyList()
        val snapped = ArtworkQuality.snapToBucket(bucketPx)
        val ladder = when {
            snapped >= ArtworkQuality.FULL.maxPx -> YTIMG_LADDER_HIGH
            snapped >= ArtworkQuality.MEDIUM.maxPx -> YTIMG_LADDER_MEDIUM
            else -> YTIMG_LADDER_SMALL
        }
        return ladder.map { variant -> "https://i.ytimg.com/vi/$videoId/$variant" }
    }

    private fun selectYoutubeThumbnailUrl(url: String, bucketPx: Int): String {
        return youtubeThumbnailCandidates(url, bucketPx).firstOrNull() ?: url
    }

    private fun transformDeezerUrl(url: String, bucketPx: Int): String {
        val targetDim = when {
            bucketPx <= ArtworkQuality.PREVIEW.maxPx -> 250
            bucketPx <= ArtworkQuality.MEDIUM.maxPx -> 500
            else -> 1000
        }
        val match = DEEZER_DIM_REGEX.find(url) ?: return url
        val type = match.groupValues[1]
        val hash = match.groupValues[2]
        val tail = match.groupValues[5]
        val prefix = url.substring(0, match.range.first)
        val suffix = url.substring(match.range.last + 1)
        return "${prefix}/${type}/${hash}/${targetDim}x${targetDim}${tail}${suffix}"
    }

    /**
     * Produces a stable canonical asset identity independent of CDN size parameters
     * and transient signature params.
     */
    fun canonicalIdentity(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        if (!isRemoteHttpUrl(trimmed)) return trimmed

        if (isYoutubeThumbnailUrl(trimmed)) {
            extractYoutubeVideoId(trimmed)?.let { vid ->
                return "ytimg://$vid"
            }
        }
        if (isDeezerImageUrl(trimmed)) {
            val dm = DEEZER_DIM_REGEX.find(trimmed)
            if (dm != null && dm.groupValues[2].isNotBlank()) {
                return "dz://${dm.groupValues[1]}/${dm.groupValues[2]}"
            }
        }
        if (isGoogleImageUrl(trimmed)) {
            val base = trimmed.substringBefore('?')
            val lastSlash = base.lastIndexOf('/')
            val eq = if (lastSlash >= 0) base.indexOf('=', lastSlash) else -1
            return if (eq > lastSlash) base.substring(0, eq) else base
        }
        return stripVolatileQueryParams(trimmed)
    }

    private val VOLATILE_QUERY_PARAMS = setOf(
        "sqp", "rs", "sigh", "expires", "expire", "token", "t", "v", "cb",
    )

    private fun stripVolatileQueryParams(url: String): String {
        val parsed = try { URI(url) } catch (_: Exception) { return url }
        val rawQuery = parsed.rawQuery ?: return url
        val keptParams = rawQuery.split('&')
            .filter { it.isNotBlank() }
            .filterNot { param ->
                val name = param.substringBefore('=').lowercase(Locale.ROOT)
                name in VOLATILE_QUERY_PARAMS || name.startsWith("_nc_") || name.startsWith("x-amz-")
            }
        val scheme = parsed.scheme ?: "https"
        val authority = parsed.rawAuthority ?: return url
        val path = parsed.rawPath.orEmpty()
        return if (keptParams.isEmpty()) {
            "$scheme://$authority$path"
        } else {
            "$scheme://$authority$path?${keptParams.joinToString("&")}"
        }
    }

    /**
     * Resolution-isolated cache key (`<canonical>#b<bucketPx>`).
     *
     * Because preview requests (`#b256`), medium requests (`#b544`), and expanded player
     * requests (`#b1200`) live in distinct cache keys, small decodes can NEVER overwrite
     * full-resolution covers on disk or in memory.
     */
    fun bucketCacheKey(rawUrl: String?, bucketPx: Int): String? {
        val canonical = canonicalIdentity(rawUrl) ?: return null
        if (isLocalPathOrContentUri(canonical)) {
            val snapped = ArtworkQuality.snapToBucket(bucketPx)
            return "$canonical#b$snapped"
        }
        val snapped = ArtworkQuality.snapToBucket(bucketPx)
        return "$canonical#b$snapped"
    }

    /**
     * Cache keys >= [bucketPx] ordered smallest-sufficient first. A smaller surface
     * can safely reuse an already-cached larger asset without making another network call.
     */
    fun candidateCacheKeys(rawUrl: String?, bucketPx: Int): List<String> {
        if (rawUrl.isNullOrBlank()) return emptyList()
        return ArtworkQuality.largerOrEqualBuckets(bucketPx)
            .mapNotNull { b -> bucketCacheKey(rawUrl, b) }
            .distinct()
    }

    /**
     * Cache keys strictly smaller than [bucketPx], ordered largest-first. Used both
     * for zero-flicker preview placeholders and read-only offline fallback display.
     */
    fun fallbackCacheKeys(rawUrl: String?, bucketPx: Int): List<String> {
        if (rawUrl.isNullOrBlank()) return emptyList()
        return ArtworkQuality.smallerBuckets(bucketPx)
            .mapNotNull { b -> bucketCacheKey(rawUrl, b) }
            .distinct()
    }
}
