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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Manages resolved artwork metadata, local high-resolution cover preservation,
 * file-dimension inspection caching, and lossless archival downloads.
 */
class ArtworkCacheManager(
    private val httpClient: OkHttpClient = defaultDownloadClient,
) {
    private val resolvedCacheLock = Any()
    private val resolvedMemoryCache = object : LinkedHashMap<String, ResolvedArtwork>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedArtwork>?): Boolean =
            size > 512
    }
    private val localBoundsCache = ConcurrentHashMap<String, Pair<Int, Int>>()
    private val lowResKnownPaths = ConcurrentHashMap.newKeySet<String>()

    fun getCachedResolved(cacheKey: String): ResolvedArtwork? =
        synchronized(resolvedCacheLock) { resolvedMemoryCache[cacheKey] }

    fun putCachedResolved(resolved: ResolvedArtwork, aliasKey: String? = null) {
        synchronized(resolvedCacheLock) {
            resolvedMemoryCache[resolved.cacheKey] = resolved
            if (aliasKey != null && aliasKey != resolved.cacheKey) {
                resolvedMemoryCache[aliasKey] = resolved
            }
        }
    }

    /**
     * Checks local pixel dimensions once per file path+size and remembers tiny
     * `downloaded_artwork` files so legacy 120px downloads never stay stuck blurry.
     */
    fun getCachedOrProbeLocalDimensions(pathOrUri: String?): Pair<Int, Int>? {
        val file = LocalArtworkProvider.resolveReadableFile(pathOrUri) ?: return null
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        localBoundsCache[key]?.let { return it }
        val dims = LocalArtworkProvider.readLocalDimensions(file.absolutePath) ?: return null
        localBoundsCache[key] = dims
        if (maxOf(dims.first, dims.second) < MIN_ACCEPTABLE_HIGH_RES_PX) {
            lowResKnownPaths.add(file.absolutePath)
        } else {
            lowResKnownPaths.remove(file.absolutePath)
        }
        return dims
    }

    /**
     * Non-blocking check using previously probed dimensions: returns true only when
     * we already observed this file to be an undersized (< 400px) downloaded cover.
     */
    fun isKnownLowResLocalDownload(coverArtPath: String?, coverSource: String?): Boolean {
        if (coverArtPath.isNullOrBlank()) return false
        if (coverSource != "downloaded_artwork") return false
        return coverArtPath in lowResKnownPaths
    }

    /**
     * Archives image bytes directly without unnecessary JPEG recompression, falling back to
     * bounded downscale only when source images exceed [MAX_ARCHIVAL_PX].
     */
    suspend fun saveRawArtworkFile(
        coversDir: File,
        keyPrefix: String,
        bytes: ByteArray,
    ): SavedImageResult? = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

        val mime = bounds.outMimeType?.lowercase().orEmpty()
        val ext = when {
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            else -> "jpg"
        }

        if (!coversDir.exists()) coversDir.mkdirs()

        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        val safeStem = sanitizeFilename(keyPrefix)

        // Preserve original compressed bytes whenever <= 2400px so genuine full-res PNG/JPEG stays untouched
        if (maxDim <= MAX_ARCHIVAL_PX) {
            val target = File(coversDir, "${safeStem}.$ext")
            val temp = File(coversDir, ".${safeStem}.$ext.tmp")
            temp.outputStream().use { it.write(bytes) }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            cleanupOtherExtensions(coversDir, safeStem, ext)
            localBoundsCache["${target.absolutePath}:${target.length()}:${target.lastModified()}"] =
                bounds.outWidth to bounds.outHeight
            if (maxDim < MIN_ACCEPTABLE_HIGH_RES_PX) {
                lowResKnownPaths.add(target.absolutePath)
            } else {
                lowResKnownPaths.remove(target.absolutePath)
            }
            return@withContext SavedImageResult(
                file = target,
                width = bounds.outWidth,
                height = bounds.outHeight,
                format = ext,
            )
        }

        // Only decode + scale down oversized images (> 2400px)
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_ARCHIVAL_PX)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return@withContext null
        val finalBitmap = scaleDownIfNeeded(decoded, MAX_ARCHIVAL_PX)
        val outExt = if (ext == "png") "png" else "jpg"
        val target = File(coversDir, "${safeStem}.$outExt")
        val temp = File(coversDir, ".${safeStem}.$outExt.tmp")
        try {
            temp.outputStream().use { out ->
                val format = if (outExt == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val quality = if (outExt == "png") 100 else 95
                finalBitmap.compress(format, quality, out)
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            cleanupOtherExtensions(coversDir, safeStem, outExt)
            val w = finalBitmap.width
            val h = finalBitmap.height
            localBoundsCache["${target.absolutePath}:${target.length()}:${target.lastModified()}"] = w to h
            return@withContext SavedImageResult(target, w, h, outExt)
        } finally {
            if (finalBitmap !== decoded) finalBitmap.recycle()
            decoded.recycle()
        }
    }

    /**
     * Downloads the highest genuine rendition from [candidateUrls] (following fallbacks such as
     * `w2400` -> `w1200` -> `i.ytimg.com` ladder) and stores lossless bytes via [saveRawArtworkFile].
     */
    suspend fun downloadHighestCandidate(
        coversDir: File,
        keyPrefix: String,
        candidateUrls: List<String>,
        minPreferredWidth: Int = MIN_ACCEPTABLE_HIGH_RES_PX,
    ): SavedImageResult? = withContext(Dispatchers.IO) {
        var bestFallback: ByteArray? = null
        var bestFallbackMaxDim = 0

        for (rawUrl in candidateUrls.distinct()) {
            if (!ArtworkUrlTransformer.isRemoteHttpUrl(rawUrl)) continue
            val bytes = fetchImageBytes(rawUrl) ?: continue
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) continue

            // YouTube occasionally serves a 120x90 grey frame placeholder on maxres failures
            if (ArtworkUrlTransformer.isYoutubeThumbnailUrl(rawUrl) &&
                opts.outWidth <= 120 && !rawUrl.contains("mqdefault")
            ) {
                continue
            }

            val dim = maxOf(opts.outWidth, opts.outHeight)
            if (dim >= minPreferredWidth) {
                return@withContext saveRawArtworkFile(coversDir, keyPrefix, bytes)
            }
            if (dim > bestFallbackMaxDim) {
                bestFallbackMaxDim = dim
                bestFallback = bytes
            }
        }
        bestFallback?.let { saveRawArtworkFile(coversDir, keyPrefix, it) }
    }

    private fun fetchImageBytes(url: String): ByteArray? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "GratiaMusic/1.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.isNotBlank() && !contentType.startsWith("image/")) return null
                val body = resp.body ?: return null
                val len = body.contentLength()
                if (len > MAX_ARTWORK_DOWNLOAD_BYTES) return null
                val bytes = body.bytes()
                if (bytes.size > MAX_ARTWORK_DOWNLOAD_BYTES || bytes.isEmpty()) return null
                bytes
            }
        } catch (_: Exception) {
            null
        }
    }

    data class SavedImageResult(
        val file: File,
        val width: Int,
        val height: Int,
        val format: String,
    )

    companion object {
        const val COVERS_DIR_NAME = "covers"
        const val MAX_ARCHIVAL_PX = 2400
        const val MIN_ACCEPTABLE_HIGH_RES_PX = 400
        private const val MAX_ARTWORK_DOWNLOAD_BYTES = 16L * 1024 * 1024 // 16 MB guard

        private val defaultDownloadClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        fun coversDirectory(context: Context): File = File(context.filesDir, COVERS_DIR_NAME)

        /**
         * Picks best high-resolution archival candidate URLs for downloading offline cover art
         * for a remote song.
         */
        fun archivalDownloadUrlsForSong(song: SongEntity): List<String> {
            val raw = song.artworkUrl?.takeIf { ArtworkUrlTransformer.isRemoteHttpUrl(it) }
                ?: song.coverArtPath?.takeIf { ArtworkUrlTransformer.isRemoteHttpUrl(it) }
                ?: return emptyList()

            val out = mutableListOf<String>()
            when {
                ArtworkUrlTransformer.isGoogleImageUrl(raw) -> {
                    ArtworkUrlTransformer.transformForBucket(raw, ArtworkQuality.FULL.maxPx)?.let { out += it }
                    ArtworkUrlTransformer.transformForBucket(raw, ArtworkQuality.ORIGINAL.maxPx)?.let { out += it }
                    ArtworkUrlTransformer.transformForBucket(raw, ArtworkQuality.MEDIUM.maxPx)?.let { out += it }
                }
                ArtworkUrlTransformer.isYoutubeThumbnailUrl(raw) -> {
                    out += ArtworkUrlTransformer.youtubeThumbnailCandidates(raw, ArtworkQuality.FULL.maxPx)
                }
                ArtworkUrlTransformer.isDeezerImageUrl(raw) -> {
                    ArtworkUrlTransformer.transformForBucket(raw, ArtworkQuality.FULL.maxPx)?.let { out += it }
                    out += raw
                }
                else -> out += raw
            }
            return out.distinct()
        }

        fun sha256Short(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }

        private fun sanitizeFilename(raw: String): String =
            raw.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").take(96)

        private fun cleanupOtherExtensions(dir: File, stem: String, keepExt: String) {
            listOf("jpg", "png", "webp").forEach { ext ->
                if (ext != keepExt) {
                    val stale = File(dir, "$stem.$ext")
                    if (stale.exists()) stale.delete()
                }
            }
        }

        private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
            var inSampleSize = 1
            while (maxOf(width / inSampleSize, height / inSampleSize) > maxDim * 2) {
                inSampleSize *= 2
            }
            return inSampleSize
        }

        private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= maxDim && h <= maxDim) return bitmap
            val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        }
    }
}
