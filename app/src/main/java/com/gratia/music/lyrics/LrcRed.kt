package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.abs

/**
 * Priority 1: **lrc.red** — Apple Music syllable/word TTML addressed directly by
 * recording ISRC (`https://lrc.red/s/{ISRC}.ttml`) or via validated candidate
 * search (`https://lrc.red/search.json?q=...`).
 *
 * Adapted from BitChord (`LrcRed.kt`, GNU GPL-3.0).
 */
class LrcRedProvider(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpGet: (suspend (String) -> String?)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.LRC_RED.id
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

    suspend fun fetchLyricsWithIsrc(
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long? = null,
        isrc: String? = null,
        videoId: String? = null,
    ): LyricsResult? = fetchDetailed(
        LyricsFetchRequest(
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            isrc = isrc,
            videoId = videoId,
        )
    ).result

    override suspend fun fetchDetailed(request: LyricsFetchRequest): LyricsFetchOutcome = withContext(Dispatchers.IO) {
        val fetcher = resolveFetcher(request)
        val normalizedBase = baseUrl.trimEnd('/') + "/"
        val cleanIsrc = request.isrc?.trim()?.uppercase()?.takeIf { ISRC_REGEX.matches(it) }
        var lastStatus: Int? = null
        var lastRejection: String? = null

        if (cleanIsrc != null) {
            val isrcUrl = "${normalizedBase}s/$cleanIsrc.ttml"
            val docResp = fetcher(isrcUrl, "application/ttml+xml, application/xml, text/plain")
            lastStatus = docResp.statusCode
            val parsed = docResp.body?.let {
                validateAndBuildResult(
                    rawTtml = it,
                    expectedDurationMs = request.durationMs,
                    matchConfidence = 98,
                    durationDifferenceMs = 0L,
                    matchedTitle = request.title,
                    matchedArtist = request.artist,
                    matchedDurationMs = request.durationMs,
                    matchedIsrc = cleanIsrc,
                    matchedVideoId = request.videoId,
                )
            }
            if (parsed?.result != null) {
                return@withContext LyricsFetchOutcome(
                    result = parsed.result,
                    httpStatus = docResp.statusCode,
                    discoveredIsrc = cleanIsrc,
                )
            }
            lastRejection = docResp.skippedReason ?: docResp.errorReason ?: parsed?.rejectionReason
        }

        val query = buildSearchQuery(request.searchTitle, request.searchArtist)
        if (query.isBlank()) {
            return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                rejectionReason = lastRejection ?: "EMPTY_SEARCH_QUERY",
            )
        }
        val searchUrl = "${normalizedBase}search.json".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("q", query)
            ?.build()
            ?.toString()
            ?: return@withContext LyricsFetchOutcome(rejectionReason = "INVALID_URL")

        val searchResp = fetcher(searchUrl, "application/json")
        lastStatus = searchResp.statusCode
        val searchBody = searchResp.body
        if (searchBody == null) {
            return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                skipped = searchResp.skippedReason != null,
                rejectionReason = searchResp.skippedReason ?: searchResp.errorReason ?: "HTTP_${lastStatus ?: -1}",
            )
        }

        val hits = runCatching { lyricsJson.decodeFromString<Response>(searchBody) }
            .getOrElse {
                return@withContext LyricsFetchOutcome(
                    httpStatus = lastStatus,
                    rejectionReason = "MALFORMED_JSON",
                )
            }
            .hits
            .orEmpty()

        if (hits.isEmpty()) {
            return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                rejectionReason = "NO_HITS",
            )
        }

        val match = best(hits, request.title, request.artist, request.durationMs)
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                rejectionReason = "WRONG_RECORDING",
            )

        val matchedIsrc = match.hit.isrc?.trim()?.uppercase()?.takeIf { ISRC_REGEX.matches(it) }
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                rejectionReason = "MISSING_MATCH_ISRC",
            )

        val docResp = fetcher("${normalizedBase}s/$matchedIsrc.ttml", "application/ttml+xml, application/xml, text/plain")
        val docBody = docResp.body
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = docResp.statusCode,
                skipped = docResp.skippedReason != null,
                rejectionReason = docResp.skippedReason ?: docResp.errorReason ?: "HTTP_${docResp.statusCode}",
            )

        val built = validateAndBuildResult(
            rawTtml = docBody,
            expectedDurationMs = request.durationMs,
            matchConfidence = match.verdict.confidence,
            durationDifferenceMs = match.verdict.durationDifferenceMs,
            matchedTitle = match.hit.title,
            matchedArtist = match.hit.artist,
            matchedDurationMs = match.hit.durationMs,
            matchedIsrc = matchedIsrc,
            matchedVideoId = request.videoId,
        )
        if (built.result != null) {
            LyricsFetchOutcome(
                result = built.result,
                httpStatus = docResp.statusCode,
                discoveredIsrc = matchedIsrc,
            )
        } else {
            LyricsFetchOutcome(
                httpStatus = docResp.statusCode,
                rejectionReason = built.rejectionReason ?: "INVALID_TTML",
            )
        }
    }

    private fun resolveFetcher(request: LyricsFetchRequest): suspend (String, String) -> LyricsHttpResponse {
        val customHttpGet = httpGet
        val sharedDoc = request.fetchDocument
        return { url, accept ->
            when {
                sharedDoc != null && customHttpGet == null -> sharedDoc(url)
                customHttpGet != null -> {
                    val start = System.currentTimeMillis()
                    val body = runCatching { customHttpGet(url) }.getOrNull()
                    if (body == null) {
                        LyricsHttpResponse(statusCode = 404, durationMs = System.currentTimeMillis() - start, errorReason = "MISS_OR_ERROR")
                    } else if (body.isBlank()) {
                        LyricsHttpResponse(statusCode = 200, durationMs = System.currentTimeMillis() - start, errorReason = "EMPTY_BODY")
                    } else {
                        LyricsHttpResponse(statusCode = 200, body = body, durationMs = System.currentTimeMillis() - start)
                    }
                }
                else -> LyricsHttp.getDetailed(url, accept = accept)
            }
        }
    }

    private fun buildSearchQuery(title: String, artist: String): String {
        val cleanTitle = LyricsMatching.forLyricsSearch(title)
        val cleanArtist = LyricsMatching.artistForLyricsSearch(artist)
        return listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun validateAndBuildResult(
        rawTtml: String,
        expectedDurationMs: Long?,
        matchConfidence: Int,
        durationDifferenceMs: Long,
        matchedTitle: String?,
        matchedArtist: String?,
        matchedDurationMs: Long?,
        matchedIsrc: String?,
        matchedVideoId: String?,
    ): BuiltResult {
        val parsed = ProviderLyrics.parseTimed(
            raw = rawTtml,
            expectedDurationMs = expectedDurationMs,
        ) ?: return BuiltResult(null, "MALFORMED_TTML_OR_NO_TIMED_LINES")

        return BuiltResult(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = parsed.syncLevel,
                providerName = name,
                matchConfidence = matchConfidence,
                durationDifferenceMs = durationDifferenceMs,
                sourceId = id,
                timingTypeLabel = when (parsed.syncLevel) {
                    SyncLevel.SYLLABLE -> "syllable"
                    SyncLevel.WORD -> "word"
                    SyncLevel.LINE -> "line"
                    SyncLevel.UNSYNCED -> "plain"
                },
                matchedTitle = matchedTitle,
                matchedArtist = matchedArtist,
                matchedDurationMs = matchedDurationMs,
                matchedIsrc = matchedIsrc,
                matchedVideoId = matchedVideoId,
            ),
            rejectionReason = null,
        )
    }

    private data class BuiltResult(val result: LyricsResult?, val rejectionReason: String?)

    internal data class SelectedHit(
        val hit: Hit,
        val verdict: LyricsMatching.MatchVerdict,
    )

    @Serializable
    internal data class Response(
        val hits: List<Hit>? = null,
        val next: String? = null,
    )

    @Serializable
    internal data class Hit(
        val isrc: String? = null,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val year: Int? = null,
        val duration: Double? = null,
    ) {
        val durationMs: Long?
            get() = duration?.takeIf { it > 0.0 }?.let { (it * 1000.0).toLong() }
    }

    companion object {
        const val PROVIDER_NAME = "lrc.red"
        const val DEFAULT_BASE_URL = "https://lrc.red/"
        private const val DURATION_TOLERANCE_MS = 3_000L
        private val ISRC_REGEX = Regex("""[A-Z]{2}[A-Z0-9]{3}\d{7}""")

        internal fun best(
            hits: List<Hit>,
            title: String,
            artist: String,
            durationMs: Long?,
        ): SelectedHit? {
            return hits.asSequence()
                .mapNotNull { hit ->
                    val candidateIsrc = hit.isrc?.trim()?.uppercase() ?: return@mapNotNull null
                    if (!ISRC_REGEX.matches(candidateIsrc)) return@mapNotNull null
                    val verdict = LyricsMatching.evaluateMatch(
                        expectedTitle = title,
                        expectedArtist = artist,
                        expectedAlbum = null,
                        expectedDurationMs = durationMs,
                        candidateTitle = hit.title,
                        candidateArtist = hit.artist,
                        candidateAlbum = hit.album,
                        candidateDurationMs = hit.durationMs,
                        maxDurationToleranceMs = DURATION_TOLERANCE_MS,
                        allowUnstatedDuration = true,
                    ) ?: return@mapNotNull null
                    SelectedHit(hit = hit, verdict = verdict)
                }
                .maxWithOrNull(
                    compareBy<SelectedHit> { it.verdict.confidence }
                        .thenByDescending { -abs(it.verdict.durationDifferenceMs) }
                )
        }
    }
}
