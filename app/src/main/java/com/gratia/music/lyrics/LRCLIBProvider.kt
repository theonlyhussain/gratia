package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Priority 10 (FINAL timed fallback): **LRCLIB** — community line-synced LRC database
 * at `https://lrclib.net/api/get` -> `https://lrclib.net/api/search`.
 *
 * Strict compliance guarantees:
 *  - Accepts ONLY valid line-synced `syncedLyrics` for the timed-lyrics fallback chain.
 *  - NEVER accepts `plainLyrics` as a valid timed result.
 *  - Sends Gratia User-Agent with version & GitHub project URL and honours HTTP `429 Retry-After`
 *    via [LyricsHttp].
 */
class LRCLIBProvider(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpGet: (suspend (String) -> String?)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.LRCLIB.id
    override val name: String = PROVIDER_NAME

    override suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        videoId: String?,
    ): LyricsResult? = fetchDetailed(
        LyricsFetchRequest(
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            videoId = videoId,
        )
    ).result

    override suspend fun fetchDetailed(request: LyricsFetchRequest): LyricsFetchOutcome = withContext(Dispatchers.IO) {
        val fetcher = resolveFetcher()
        val queryTitle = request.searchTitle
        val queryArtist = request.searchArtist
        val queryAlbum = request.album?.takeIf { it.isNotBlank() }

        val getOutcome = tryGetEndpoint(
            expectedTitle = request.title,
            expectedArtist = request.artist,
            expectedAlbum = request.album,
            expectedDurationMs = request.durationMs,
            queryTitle = queryTitle,
            queryArtist = queryArtist,
            queryAlbum = queryAlbum,
            fetcher = fetcher,
        )
        if (getOutcome.result != null) {
            return@withContext getOutcome.copy(
                result = getOutcome.result.copy(
                    matchedIsrc = request.isrc,
                    matchedVideoId = request.videoId,
                )
            )
        }
        // Respect rate-limit cooldown immediately without piling on /api/search.
        if (getOutcome.httpStatus == 429) {
            return@withContext getOutcome
        }

        val searchOutcome = trySearchEndpoint(
            expectedTitle = request.title,
            expectedArtist = request.artist,
            expectedAlbum = request.album,
            expectedDurationMs = request.durationMs,
            queryTitle = queryTitle,
            queryArtist = queryArtist,
            fetcher = fetcher,
        )
        if (searchOutcome.result != null) {
            return@withContext searchOutcome.copy(
                result = searchOutcome.result.copy(
                    matchedIsrc = request.isrc,
                    matchedVideoId = request.videoId,
                )
            )
        }
        searchOutcome
    }

    private fun resolveFetcher(): suspend (String) -> LyricsHttpResponse {
        val custom = httpGet
        return if (custom != null) {
            { url ->
                val start = System.currentTimeMillis()
                val body = runCatching { custom(url) }.getOrNull()
                when {
                    body == null -> LyricsHttpResponse(statusCode = 404, durationMs = System.currentTimeMillis() - start, errorReason = "MISS_OR_ERROR")
                    body.isBlank() -> LyricsHttpResponse(statusCode = 200, durationMs = System.currentTimeMillis() - start, errorReason = "EMPTY_BODY")
                    else -> LyricsHttpResponse(statusCode = 200, body = body, durationMs = System.currentTimeMillis() - start)
                }
            }
        } else {
            { url -> LyricsHttp.getDetailed(url, accept = "application/json") }
        }
    }

    private suspend fun tryGetEndpoint(
        expectedTitle: String,
        expectedArtist: String,
        expectedAlbum: String?,
        expectedDurationMs: Long?,
        queryTitle: String,
        queryArtist: String,
        queryAlbum: String?,
        fetcher: suspend (String) -> LyricsHttpResponse,
    ): LyricsFetchOutcome {
        if (queryTitle.isBlank()) return LyricsFetchOutcome(rejectionReason = "EMPTY_TITLE")
        val url = "${normalizedBaseUrl()}api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", queryTitle)
            .apply {
                if (queryArtist.isNotBlank()) addQueryParameter("artist_name", queryArtist)
                if (!queryAlbum.isNullOrBlank()) addQueryParameter("album_name", queryAlbum)
                if (expectedDurationMs != null && expectedDurationMs > 0L) {
                    addQueryParameter("duration", (expectedDurationMs / 1000L).toString())
                }
            }
            .build()
            .toString()

        val resp = fetcher(url)
        val body = resp.body ?: return LyricsFetchOutcome(
            httpStatus = resp.statusCode,
            skipped = resp.skippedReason != null,
            rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
        )
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return LyricsFetchOutcome(httpStatus = resp.statusCode, rejectionReason = "MALFORMED_JSON")

        return evaluateCandidateJson(
            json = json,
            expectedTitle = expectedTitle,
            expectedArtist = expectedArtist,
            expectedAlbum = expectedAlbum,
            expectedDurationMs = expectedDurationMs,
            requireFieldValidation = false,
            httpStatus = resp.statusCode,
        )
    }

    private suspend fun trySearchEndpoint(
        expectedTitle: String,
        expectedArtist: String,
        expectedAlbum: String?,
        expectedDurationMs: Long?,
        queryTitle: String,
        queryArtist: String,
        fetcher: suspend (String) -> LyricsHttpResponse,
    ): LyricsFetchOutcome {
        if (queryTitle.isBlank()) return LyricsFetchOutcome(rejectionReason = "EMPTY_TITLE")
        val url = "${normalizedBaseUrl()}api/search".toHttpUrl().newBuilder()
            .apply {
                addQueryParameter("track_name", queryTitle)
                if (queryArtist.isNotBlank()) addQueryParameter("artist_name", queryArtist)
            }
            .build()
            .toString()

        val resp = fetcher(url)
        val body = resp.body ?: return LyricsFetchOutcome(
            httpStatus = resp.statusCode,
            skipped = resp.skippedReason != null,
            rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
        )
        val array = runCatching { JSONArray(body) }.getOrNull()
            ?: return LyricsFetchOutcome(httpStatus = resp.statusCode, rejectionReason = "MALFORMED_SEARCH_JSON")

        if (array.length() == 0) {
            return LyricsFetchOutcome(httpStatus = resp.statusCode, rejectionReason = "EMPTY_SEARCH_RESULTS")
        }

        var bestResult: LyricsResult? = null
        var sawPlainOnly = false
        for (i in 0 until array.length()) {
            val candidateJson = array.optJSONObject(i) ?: continue
            val evaluated = evaluateCandidateJson(
                json = candidateJson,
                expectedTitle = expectedTitle,
                expectedArtist = expectedArtist,
                expectedAlbum = expectedAlbum,
                expectedDurationMs = expectedDurationMs,
                requireFieldValidation = true,
                httpStatus = resp.statusCode,
            )
            val cand = evaluated.result
            if (cand != null) {
                if (bestResult == null || cand.matchConfidence > bestResult.matchConfidence ||
                    (cand.matchConfidence == bestResult.matchConfidence && cand.durationDifferenceMs < bestResult.durationDifferenceMs)
                ) {
                    bestResult = cand
                }
            } else if (evaluated.rejectionReason == "PLAIN_ONLY_REJECTED") {
                sawPlainOnly = true
            }
        }

        return if (bestResult != null) {
            LyricsFetchOutcome(result = bestResult, httpStatus = resp.statusCode)
        } else {
            LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = if (sawPlainOnly) "PLAIN_ONLY_REJECTED" else "NO_VALID_SYNCED_CANDIDATE",
            )
        }
    }

    private fun evaluateCandidateJson(
        json: JSONObject,
        expectedTitle: String,
        expectedArtist: String,
        expectedAlbum: String?,
        expectedDurationMs: Long?,
        requireFieldValidation: Boolean,
        httpStatus: Int,
    ): LyricsFetchOutcome {
        if (json.optBoolean("instrumental", false)) {
            return LyricsFetchOutcome(httpStatus = httpStatus, rejectionReason = "INSTRUMENTAL")
        }

        val syncedLyrics = json.optString("syncedLyrics", "").trim().takeIf { it.isNotEmpty() && it != "null" }
        val plainLyrics = json.optString("plainLyrics", "").trim().takeIf { it.isNotEmpty() && it != "null" }
        if (syncedLyrics == null) {
            val reason = if (plainLyrics != null) "PLAIN_ONLY_REJECTED" else "EMPTY_LYRICS"
            return LyricsFetchOutcome(httpStatus = httpStatus, rejectionReason = reason)
        }

        val trackName = json.optString("trackName", "")
            .ifBlank { json.optString("name", "") }
            .takeIf { it.isNotBlank() }
        val artistName = json.optString("artistName", "").takeIf { it.isNotBlank() }
        val albumName = json.optString("albumName", "").takeIf { it.isNotBlank() }
        val durationSec = json.optDouble("duration", Double.NaN)
            .takeIf { it.isFinite() && it > 0.0 }
        val candDurationMs = durationSec?.let { (it * 1000.0).toLong() }

        val verdict = if (trackName != null && artistName != null) {
            LyricsMatching.evaluateMatch(
                expectedTitle = expectedTitle,
                expectedArtist = expectedArtist,
                expectedAlbum = expectedAlbum,
                expectedDurationMs = expectedDurationMs,
                candidateTitle = trackName,
                candidateArtist = artistName,
                candidateAlbum = albumName,
                candidateDurationMs = candDurationMs,
                maxDurationToleranceMs = MAX_DURATION_TOLERANCE_MS,
                allowUnstatedDuration = !requireFieldValidation,
            ) ?: return LyricsFetchOutcome(httpStatus = httpStatus, rejectionReason = "WRONG_RECORDING")
        } else {
            if (requireFieldValidation) {
                return LyricsFetchOutcome(httpStatus = httpStatus, rejectionReason = "MISSING_CANDIDATE_METADATA")
            }
            val diff = if (expectedDurationMs != null && expectedDurationMs > 0L && candDurationMs != null) {
                val d = abs(expectedDurationMs - candDurationMs)
                if (d > MAX_DURATION_TOLERANCE_MS) {
                    return LyricsFetchOutcome(httpStatus = httpStatus, rejectionReason = "DURATION_MISMATCH")
                }
                d
            } else {
                0L
            }
            LyricsMatching.MatchVerdict(confidence = 85, durationDifferenceMs = diff)
        }

        val parsed = ProviderLyrics.parseTimed(
            raw = syncedLyrics,
            expectedDurationMs = expectedDurationMs,
        ) ?: return LyricsFetchOutcome(httpStatus = httpStatus, rejectionReason = "INVALID_SYNCED_LRC")

        // LRCLIB is classified as a line-synced fallback unless explicitly verified word runs exist,
        // and standard LRCLIB syncedLyrics contains only line timestamps.
        val resolvedSync = if (parsed.syncLevel.priority >= SyncLevel.WORD.priority) parsed.syncLevel else SyncLevel.LINE
        return LyricsFetchOutcome(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = resolvedSync,
                providerName = name,
                matchConfidence = verdict.confidence,
                durationDifferenceMs = verdict.durationDifferenceMs,
                sourceId = id,
                timingTypeLabel = if (resolvedSync == SyncLevel.LINE) "line" else parsed.formatLabel.lowercase(),
                matchedTitle = trackName ?: expectedTitle,
                matchedArtist = artistName ?: expectedArtist,
                matchedDurationMs = candDurationMs ?: expectedDurationMs,
            ),
            httpStatus = httpStatus,
        )
    }

    private fun normalizedBaseUrl(): String = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"

    companion object {
        const val PROVIDER_NAME = "LRCLIB"
        const val DEFAULT_BASE_URL = "https://lrclib.net/"
        private const val MAX_DURATION_TOLERANCE_MS = 10_000L
    }
}
