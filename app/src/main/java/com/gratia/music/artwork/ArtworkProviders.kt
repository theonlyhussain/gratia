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
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Thumbnail entry parsed from YouTube / Innertube JSON before selection.
 */
data class RawThumbnail(
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
) {
    val pixelArea: Long
        get() = if ((width ?: 0) > 0 && (height ?: 0) > 0) width!!.toLong() * height!!.toLong() else 0L

    val aspectRatio: Double?
        get() = if ((width ?: 0) > 0 && (height ?: 0) > 0) width!!.toDouble() / height!!.toDouble() else null

    val isSquare: Boolean
        get() = aspectRatio?.let { it in 0.85..1.15 } ?: true
}

/**
 * Inspects full YouTube Music thumbnail arrays (never assuming `lastOrNull()` is largest),
 * distinguishes square release covers from wide video frames, and produces upgraded bucketed
 * `googleusercontent.com` / `ggpht.com` candidates plus `i.ytimg.com` fallback chains.
 */
object YouTubeMusicArtworkProvider {

    /**
     * Selects the highest-resolution appropriate thumbnail from [thumbnails].
     *
     * When [preferSquare] is true (tracks, albums, playlists), square artwork at high
     * resolution wins over slightly wider widescreen video stills unless only wide assets exist.
     */
    fun selectBestThumbnail(
        thumbnails: List<RawThumbnail>,
        preferSquare: Boolean = true,
    ): RawThumbnail? {
        val valid = thumbnails.filter { it.url.isNotBlank() }
        if (valid.isEmpty()) return null

        val withDims = valid.map { thumb ->
            if (thumb.width != null && thumb.height != null) {
                thumb
            } else {
                val parsed = ArtworkUrlTransformer.parseDimensions(thumb.url)
                if (parsed != null) thumb.copy(width = parsed.first, height = parsed.second) else thumb
            }
        }

        val pool = if (preferSquare) {
            val usableSquare = withDims.filter { it.isSquare && (it.width ?: 120) >= 60 }
            usableSquare.ifEmpty { withDims }
        } else {
            withDims
        }

        return pool.maxWithOrNull(
            compareBy<RawThumbnail>(
                { it.pixelArea },
                { maxOf(it.width ?: 0, it.height ?: 0) },
                { if (ArtworkUrlTransformer.isGoogleImageUrl(it.url)) 1 else 0 },
            )
        )
    }

    fun resolveCandidates(spec: ArtworkRequestSpec): List<ArtworkCandidate> {
        val out = mutableListOf<ArtworkCandidate>()
        val targetBucket = spec.quality.maxPx

        spec.rawUrl?.takeIf { ArtworkUrlTransformer.isRemoteHttpUrl(it) }?.let { raw ->
            when {
                ArtworkUrlTransformer.isGoogleImageUrl(raw) -> {
                    val upgraded = ArtworkUrlTransformer.transformForBucket(
                        rawUrl = raw,
                        bucketPx = targetBucket,
                        preserveAspectRatio = spec.preserveAspectRatio,
                    ) ?: raw
                    val dims = ArtworkUrlTransformer.parseDimensions(upgraded)
                    out += ArtworkCandidate(
                        source = ArtworkSource.YOUTUBE_MUSIC,
                        entityType = spec.entityType,
                        url = raw,
                        resolvedUrl = upgraded,
                        width = dims?.first ?: targetBucket,
                        height = dims?.second ?: targetBucket,
                        confidence = 1.0f,
                        matchReason = "ytm_google_bucketed",
                    )
                }

                ArtworkUrlTransformer.isYoutubeThumbnailUrl(raw) -> {
                    val chain = ArtworkUrlTransformer.youtubeThumbnailCandidates(raw, targetBucket)
                    chain.forEachIndexed { idx, candidateUrl ->
                        val estWidth = estimateYtImgWidth(candidateUrl)
                        val estHeight = estimateYtImgHeight(candidateUrl)
                        out += ArtworkCandidate(
                            source = ArtworkSource.YOUTUBE_MUSIC,
                            entityType = spec.entityType,
                            url = raw,
                            resolvedUrl = candidateUrl,
                            width = estWidth,
                            height = estHeight,
                            confidence = (1.0f - idx * 0.05f).coerceAtLeast(0.6f),
                            matchReason = "ytimg_ladder_$idx",
                        )
                    }
                }
            }
        }

        // Synthesize fallback video thumbnail chain if videoId is available and primary missing/weak
        val vid = spec.videoId?.takeIf { it.isNotBlank() }
        if (vid != null && spec.entityType == ArtworkEntityType.TRACK) {
            val ytUrls = ArtworkUrlTransformer.youtubeThumbnailCandidatesForVideoId(vid, targetBucket)
            ytUrls.forEachIndexed { idx, candidateUrl ->
                if (out.none { it.resolvedUrl == candidateUrl }) {
                    out += ArtworkCandidate(
                        source = ArtworkSource.YOUTUBE_MUSIC,
                        entityType = spec.entityType,
                        url = candidateUrl,
                        resolvedUrl = candidateUrl,
                        width = estimateYtImgWidth(candidateUrl),
                        height = estimateYtImgHeight(candidateUrl),
                        confidence = (0.85f - idx * 0.05f).coerceAtLeast(0.5f),
                        matchReason = "ytm_videoid_ladder_$idx",
                    )
                }
            }
        }
        return out
    }

    private fun estimateYtImgWidth(url: String): Int = when {
        url.contains("maxresdefault") || url.contains("hq720") -> 1280
        url.contains("sddefault") -> 640
        url.contains("hqdefault") -> 480
        else -> 320
    }

    private fun estimateYtImgHeight(url: String): Int = when {
        url.contains("maxresdefault") || url.contains("hq720") -> 720
        url.contains("sddefault") -> 480
        url.contains("hqdefault") -> 360
        else -> 180
    }
}

/**
 * Fallback high-resolution catalog provider backed by Deezer's unauthenticated public API.
 *
 * Improvements over earlier `limit=1` lookups:
 * - Supports direct ISRC resolution (`api.deezer.com/track/isrc:<ISRC>`) when available.
 * - Searches up to `limit=10` candidates and scores title, artist, album, duration, and
 *   edition/version tags (`Live`, `Remix`, `Acoustic`, `Instrumental`, `Karaoke`, `Cover`).
 * - Rejects Deezer blank/placeholder artist avatars (`/images/artist//`).
 * - Bounded concurrency ([Semaphore]), timeouts, and 429/quota retry backoff.
 */
class DeezerArtworkProvider(
    private val httpClient: OkHttpClient = defaultHttpClient,
) {
    private val concurrencyGate = Semaphore(2)
    @Volatile
    private var lastRequestMs: Long = 0L

    suspend fun resolveCandidates(spec: ArtworkRequestSpec): List<ArtworkCandidate> =
        withContext(Dispatchers.IO) {
            when (spec.entityType) {
                ArtworkEntityType.TRACK -> resolveTrack(spec)
                ArtworkEntityType.ALBUM -> resolveAlbum(spec)
                ArtworkEntityType.ARTIST -> resolveArtist(spec)
                ArtworkEntityType.PLAYLIST -> emptyList()
            }
        }

    private suspend fun resolveTrack(spec: ArtworkRequestSpec): List<ArtworkCandidate> {
        val isrc = ArtworkTrackMatcher.normalizeIsrc(spec.isrc)
        if (isrc != null) {
            val isrcJson = executeJson("https://api.deezer.com/track/isrc:$isrc")
            if (isrcJson != null && !isrcJson.has("error")) {
                parseTrackCandidate(spec, isrcJson, forceIsrc = isrc)?.let { return listOf(it) }
            }
        }

        val title = spec.title?.trim()?.takeIf { it.isNotBlank() } ?: return emptyList()
        val artist = spec.artist?.trim()?.takeIf { it.isNotBlank() }.orEmpty()
        val strictQuery = buildString {
            if (artist.isNotBlank()) append("artist:\"$artist\" ")
            append("track:\"$title\"")
        }

        val strictJson = executeJson(
            "https://api.deezer.com/search?q=${encode(strictQuery)}&limit=10"
        )
        val candidates = parseSearchTracks(spec, strictJson)
        if (candidates.isNotEmpty()) return candidates

        // Fallback broad search if strict quoted syntax returned nothing
        val broadQuery = listOfNotNull(artist.takeIf { it.isNotBlank() }, title).joinToString(" ")
        val broadJson = executeJson(
            "https://api.deezer.com/search?q=${encode(broadQuery)}&limit=10"
        )
        return parseSearchTracks(spec, broadJson)
    }

    private fun parseSearchTracks(spec: ArtworkRequestSpec, root: JSONObject?): List<ArtworkCandidate> {
        val data = root?.optJSONArray("data") ?: return emptyList()
        val scored = mutableListOf<ArtworkCandidate>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            parseTrackCandidate(spec, obj, forceIsrc = null)?.let { scored += it }
        }
        return scored.sortedByDescending { it.confidence }
    }

    private fun parseTrackCandidate(
        spec: ArtworkRequestSpec,
        obj: JSONObject,
        forceIsrc: String?,
    ): ArtworkCandidate? {
        val candTitle = obj.optString("title").takeIf { it.isNotBlank() } ?: return null
        val candArtist = obj.optJSONObject("artist")?.optString("name").orEmpty()
        val albumObj = obj.optJSONObject("album")
        val candAlbum = albumObj?.optString("title")
        val candDurationMs = obj.optLong("duration", 0L).takeIf { it > 0 }?.times(1000L)
        val candIsrc = obj.optString("isrc").takeIf { it.isNotBlank() } ?: forceIsrc

        val rawCover = albumObj?.optString("cover_xl")?.takeIf { it.isNotBlank() }
            ?: albumObj?.optString("cover_big")?.takeIf { it.isNotBlank() }
            ?: return null
        if (!isValidDeezerCoverUrl(rawCover)) return null

        val match = ArtworkTrackMatcher.matchTrack(
            targetTitle = spec.title.orEmpty(),
            targetArtist = spec.artist.orEmpty(),
            targetAlbum = spec.album,
            targetDurationMs = spec.durationMs,
            targetIsrc = spec.isrc,
            candidateTitle = candTitle,
            candidateArtist = candArtist,
            candidateAlbum = candAlbum,
            candidateDurationMs = candDurationMs,
            candidateIsrc = candIsrc,
        )
        if (!match.accepted) return null

        val sized = ArtworkUrlTransformer.transformForBucket(rawCover, spec.quality.maxPx) ?: rawCover
        val dims = ArtworkUrlTransformer.parseDimensions(sized) ?: (1000 to 1000)
        return ArtworkCandidate(
            source = ArtworkSource.DEEZER,
            entityType = ArtworkEntityType.TRACK,
            url = rawCover,
            resolvedUrl = sized,
            width = dims.first,
            height = dims.second,
            confidence = match.confidence,
            matchReason = match.reason,
            isrcMatched = match.isrcMatched,
            externalAlbumId = albumObj?.optLong("id", 0L)?.takeIf { it > 0L },
        )
    }

    private suspend fun resolveAlbum(spec: ArtworkRequestSpec): List<ArtworkCandidate> {
        val albumTitle = (spec.album ?: spec.title)?.trim()?.takeIf { it.isNotBlank() } ?: return emptyList()
        val artist = spec.artist?.trim().orEmpty()
        val q = listOfNotNull(artist.takeIf { it.isNotBlank() }, albumTitle).joinToString(" ")
        val root = executeJson("https://api.deezer.com/search/album?q=${encode(q)}&limit=10") ?: return emptyList()
        val data = root.optJSONArray("data") ?: return emptyList()
        val scored = mutableListOf<ArtworkCandidate>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            val candTitle = obj.optString("title").takeIf { it.isNotBlank() } ?: continue
            val candArtist = obj.optJSONObject("artist")?.optString("name")
            val rawCover = obj.optString("cover_xl").takeIf { it.isNotBlank() }
                ?: obj.optString("cover_big").takeIf { it.isNotBlank() }
                ?: continue
            if (!isValidDeezerCoverUrl(rawCover)) continue

            val match = ArtworkTrackMatcher.matchAlbum(albumTitle, artist.ifBlank { null }, candTitle, candArtist)
            if (!match.accepted) continue
            val sized = ArtworkUrlTransformer.transformForBucket(rawCover, spec.quality.maxPx) ?: rawCover
            val dims = ArtworkUrlTransformer.parseDimensions(sized) ?: (1000 to 1000)
            scored += ArtworkCandidate(
                source = ArtworkSource.DEEZER,
                entityType = ArtworkEntityType.ALBUM,
                url = rawCover,
                resolvedUrl = sized,
                width = dims.first,
                height = dims.second,
                confidence = match.confidence,
                matchReason = match.reason,
            )
        }
        return scored.sortedByDescending { it.confidence }
    }

    private suspend fun resolveArtist(spec: ArtworkRequestSpec): List<ArtworkCandidate> {
        val name = spec.artist?.trim()?.takeIf { it.isNotBlank() }
            ?: spec.title?.trim()?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        val root = executeJson("https://api.deezer.com/search/artist?q=${encode(name)}&limit=10") ?: return emptyList()
        val data = root.optJSONArray("data") ?: return emptyList()
        val scored = mutableListOf<ArtworkCandidate>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            val candName = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
            val rawPic = obj.optString("picture_xl").takeIf { it.isNotBlank() }
                ?: obj.optString("picture_big").takeIf { it.isNotBlank() }
                ?: continue
            if (!isValidDeezerCoverUrl(rawPic)) continue

            val match = ArtworkTrackMatcher.matchArtist(name, candName)
            if (!match.accepted) continue
            val sized = ArtworkUrlTransformer.transformForBucket(rawPic, spec.quality.maxPx) ?: rawPic
            val dims = ArtworkUrlTransformer.parseDimensions(sized) ?: (1000 to 1000)
            scored += ArtworkCandidate(
                source = ArtworkSource.DEEZER,
                entityType = ArtworkEntityType.ARTIST,
                url = rawPic,
                resolvedUrl = sized,
                width = dims.first,
                height = dims.second,
                confidence = match.confidence,
                matchReason = match.reason,
            )
        }
        return scored.sortedByDescending { it.confidence }
    }

    private suspend fun executeJson(url: String): JSONObject? = concurrencyGate.withPermit {
        var backoffMs = 250L
        repeat(2) { attempt ->
            val now = System.currentTimeMillis()
            val gap = now - lastRequestMs
            if (gap in 0 until MIN_GAP_MS) delay(MIN_GAP_MS - gap)
            lastRequestMs = System.currentTimeMillis()
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "GratiaMusic/1.0")
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (response.code == 429 || response.code >= 500) {
                        if (attempt == 0) {
                            delay(backoffMs)
                            backoffMs *= 2
                            return@repeat
                        }
                        return null
                    }
                    if (!response.isSuccessful) return null
                    val body = response.body?.string() ?: return null
                    val json = JSONObject(body)
                    // Deezer reports quota throttling inside JSON `error.code == 4`
                    val errCode = json.optJSONObject("error")?.optInt("code", -1) ?: -1
                    if (errCode == 4 && attempt == 0) {
                        delay(backoffMs)
                        backoffMs *= 2
                        return@repeat
                    }
                    return json
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { Log.w(TAG, "Deezer lookup attempt=${attempt + 1} failed: ${e.message}") }
                if (attempt == 0) delay(backoffMs)
            }
        }
        null
    }

    companion object {
        private const val TAG = "DeezerArtworkProvider"
        private const val MIN_GAP_MS = 120L

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
        }

        private fun encode(v: String): String = URLEncoder.encode(v, "UTF-8")

        internal fun isValidDeezerCoverUrl(url: String): Boolean {
            if (url.isBlank()) return false
            // Deezer leaves empty double slashes (`/images/artist//1000x1000-...`) when no portrait exists
            if (url.contains("/images/artist//") || url.contains("/images/cover//")) return false
            if (url.contains("d41d8cd98f00b204e9800998ecf8427e")) return false // empty MD5 placeholder hash
            return true
        }
    }
}

/**
 * Local embedded & user-custom artwork handler that preserves user choices and authentic
 * embedded cover resolution without lossy downscaling.
 */
object LocalArtworkProvider {

    private val PROTECTED_SOURCES = setOf("user_custom", "user_picked", "custom", "local_custom")

    fun isProtectedCustomSource(coverSource: String?): Boolean =
        coverSource?.lowercase()?.let { it in PROTECTED_SOURCES } == true

    /**
     * Reads true pixel bounds of a local image path or `file://` URI without allocating pixels.
     */
    fun readLocalDimensions(pathOrUri: String?): Pair<Int, Int>? {
        val file = resolveReadableFile(pathOrUri) ?: return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }

    fun resolveReadableFile(pathOrUri: String?): File? {
        if (pathOrUri.isNullOrBlank()) return null
        val trimmed = pathOrUri.trim()
        val path = when {
            trimmed.startsWith("file://", ignoreCase = true) -> Uri.parse(trimmed).path ?: return null
            trimmed.startsWith("/") -> trimmed
            else -> return null
        }
        return File(path).takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Extracts raw embedded cover bytes directly from an audio file without recompression.
     */
    fun extractEmbeddedBytes(context: Context, localUri: String?, localPath: String?): ByteArray? {
        val mmr = MediaMetadataRetriever()
        return try {
            val file = localPath?.let(::File)?.takeIf { it.isFile && it.canRead() }
            if (file != null) {
                mmr.setDataSource(file.absolutePath)
            } else if (!localUri.isNullOrBlank()) {
                mmr.setDataSource(context, Uri.parse(localUri))
            } else {
                return null
            }
            mmr.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    /**
     * Guards against overwriting high-res or user-selected local covers with inferior art.
     */
    fun shouldReplaceExisting(
        existingPath: String?,
        existingSource: String?,
        newWidth: Int?,
        newHeight: Int?,
        isNewUserSelected: Boolean = false,
    ): Boolean {
        if (isNewUserSelected) return true
        if (isProtectedCustomSource(existingSource)) return false
        val existingFile = resolveReadableFile(existingPath) ?: return true
        val (curW, curH) = readLocalDimensions(existingFile.absolutePath) ?: return true
        val currentMax = maxOf(curW, curH)
        val candidateMax = maxOf(newWidth ?: 0, newHeight ?: 0)
        // If current is already clean high-res (>= 600px), never downgrade to smaller art
        if (currentMax >= 600 && candidateMax > 0 && candidateMax <= currentMax) return false
        return candidateMax == 0 || candidateMax > currentMax || currentMax < 400
    }
}
