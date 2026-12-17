package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.abs

/**
 * Priority 2: **BiniLyrics** — Apple Music TTML indexed by recording ISRC or
 * validated track/artist/album/duration search at `https://lyrics-api.binimum.org/`.
 *
 * The search response identifies the recording (`isrc` + `lyricsUrl`) and does NOT
 * contain the lyrics directly; step 2 fetches and parses the TTML document at
 * `lyricsUrl`. Any discovered ISRC is propagated to the repository so `lrc.red` and
 * `LyricsPlus` can match the exact recording.
 *
 * Adapted from BitChord (`BiniLyrics.kt`, GNU GPL-3.0).
 */
class BiniLyricsProvider(
    private val baseUrl: String = DEFAULT_BASE,
    private val httpGet: (suspend (String) -> String?)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.BINI_LYRICS.id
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
        val fetcher = resolveFetcher(request)
        val ident = identifyDetailed(
            title = request.searchTitle,
            artist = request.searchArtist,
            durationMs = request.durationMs ?: 0L,
            album = request.album,
            isrc = request.isrc,
            baseUrl = baseUrl,
            fetcher = fetcher,
        )
        val hit = ident.hit
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = ident.httpStatus,
                skipped = ident.skipped,
                rejectionReason = ident.rejectionReason ?: "NO_VALID_HIT",
            )

        val documentUrl = hit.lyricsUrl?.trim()?.takeIf { it.isNotBlank() }
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = ident.httpStatus,
                discoveredIsrc = hit.isrc,
                rejectionReason = "MISSING_LYRICS_URL",
            )

        val docResp = fetcher(documentUrl, "application/ttml+xml, application/xml, text/plain")
        val rawBody = docResp.body
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = docResp.statusCode,
                discoveredIsrc = hit.isrc,
                skipped = docResp.skippedReason != null,
                rejectionReason = docResp.skippedReason ?: docResp.errorReason ?: "HTTP_${docResp.statusCode}",
            )

        val parsed = ProviderLyrics.parseTimed(
            raw = rawBody,
            expectedDurationMs = request.durationMs,
        ) ?: return@withContext LyricsFetchOutcome(
            httpStatus = docResp.statusCode,
            discoveredIsrc = hit.isrc,
            rejectionReason = "INVALID_TTML_OR_NO_TIMED_LINES",
        )

        val durDiff = durationDifferenceMs(hit, request.durationMs)
        LyricsFetchOutcome(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = parsed.syncLevel,
                providerName = name,
                matchConfidence = MATCH_CONFIDENCE,
                durationDifferenceMs = durDiff,
                sourceId = id,
                timingTypeLabel = when (parsed.syncLevel) {
                    SyncLevel.SYLLABLE -> "syllable"
                    SyncLevel.WORD -> "word"
                    SyncLevel.LINE -> "line"
                    SyncLevel.UNSYNCED -> "plain"
                },
                matchedTitle = hit.trackName,
                matchedArtist = hit.artistName,
                matchedDurationMs = hit.duration?.takeIf { it > 0 }?.let { it * 1000L },
                matchedIsrc = hit.isrc?.trim()?.uppercase(),
                matchedVideoId = request.videoId,
            ),
            httpStatus = docResp.statusCode,
            discoveredIsrc = hit.isrc?.trim()?.uppercase(),
        )
    }

    private fun resolveFetcher(request: LyricsFetchRequest): suspend (String, String) -> LyricsHttpResponse {
        val custom = httpGet
        val shared = request.fetchDocument
        return { url, accept ->
            when {
                shared != null && custom == null -> shared(url)
                custom != null -> {
                    val start = System.currentTimeMillis()
                    val body = runCatching { custom(url) }.getOrNull()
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

    companion object {
        const val PROVIDER_NAME = "BiniLyrics"
        const val DEFAULT_BASE = "https://lyrics-api.binimum.org/"
        private const val MATCH_CONFIDENCE = 92

        internal data class IdentifyOutcome(
            val hit: BiniLyrics.Hit? = null,
            val httpStatus: Int? = null,
            val skipped: Boolean = false,
            val rejectionReason: String? = null,
        )

        internal suspend fun identifyDetailed(
            title: String,
            artist: String,
            durationMs: Long,
            album: String? = null,
            isrc: String? = null,
            baseUrl: String = DEFAULT_BASE,
            fetcher: suspend (String, String) -> LyricsHttpResponse = { url, accept -> LyricsHttp.getDetailed(url, accept = accept) },
        ): IdentifyOutcome = withContext(Dispatchers.IO) {
            val url = baseUrl.toHttpUrl().newBuilder().apply {
                val normalizedIsrc = isrc?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
                if (normalizedIsrc != null) {
                    addQueryParameter("isrc", normalizedIsrc)
                } else {
                    addQueryParameter("track", title)
                    addQueryParameter("artist", artist)
                    if (!album.isNullOrBlank()) addQueryParameter("album", album)
                    val seconds = durationMs / 1000L
                    if (seconds > 0L) addQueryParameter("duration", seconds.toString())
                }
            }.build().toString()

            val resp = fetcher(url, "application/json")
            val body = resp.body
                ?: return@withContext IdentifyOutcome(
                    httpStatus = resp.statusCode,
                    skipped = resp.skippedReason != null,
                    rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
                )

            val decoded = runCatching { lyricsJson.decodeFromString<BiniLyrics.Response>(body) }
                .getOrElse {
                    return@withContext IdentifyOutcome(
                        httpStatus = resp.statusCode,
                        rejectionReason = "MALFORMED_JSON",
                    )
                }

            val results = decoded.results.orEmpty()
            if (results.isEmpty()) {
                return@withContext IdentifyOutcome(
                    httpStatus = resp.statusCode,
                    rejectionReason = "EMPTY_RESULTS",
                )
            }

            val selected = if (!isrc.isNullOrBlank()) {
                results.firstOrNull { !it.lyricsUrl.isNullOrBlank() }
            } else {
                best(results, title, artist, durationMs)
            }

            if (selected == null) {
                IdentifyOutcome(httpStatus = resp.statusCode, rejectionReason = "WRONG_RECORDING")
            } else {
                IdentifyOutcome(hit = selected, httpStatus = resp.statusCode)
            }
        }

        internal fun best(
            results: List<BiniLyrics.Hit>,
            title: String,
            artist: String,
            durationMs: Long,
        ): BiniLyrics.Hit? {
            return results.asSequence()
                .mapNotNull { hit ->
                    if (hit.lyricsUrl.isNullOrBlank()) return@mapNotNull null
                    val verdict = LyricsMatching.evaluateMatch(
                        expectedTitle = title,
                        expectedArtist = artist,
                        expectedAlbum = null,
                        expectedDurationMs = durationMs.takeIf { it > 0L },
                        candidateTitle = hit.trackName,
                        candidateArtist = hit.artistName,
                        candidateAlbum = hit.albumName,
                        candidateDurationMs = hit.duration?.takeIf { it > 0 }?.let { it * 1000L },
                        maxDurationToleranceMs = 3_000L,
                        allowUnstatedDuration = true,
                    ) ?: return@mapNotNull null
                    hit to verdict
                }
                .maxWithOrNull(
                    compareBy<Pair<BiniLyrics.Hit, LyricsMatching.MatchVerdict>> { it.second.confidence }
                        .thenByDescending { -abs(it.second.durationDifferenceMs) }
                )
                ?.first
        }

        internal fun durationDifferenceMs(hit: BiniLyrics.Hit, durationMs: Long?): Long {
            val wanted = durationMs?.takeIf { it > 0 } ?: return 0L
            val gotSeconds = hit.duration?.takeIf { it > 0 } ?: return 0L
            return abs(wanted - gotSeconds * 1000L)
        }
    }
}

/**
 * Shared singleton facade preserved for compatibility with existing callers & unit tests.
 */
object BiniLyrics : LyricsProvider {
    private val delegate = BiniLyricsProvider()

    override val id: String = delegate.id
    override val name: String = delegate.name

    data class Match(val isrc: String?, val lines: List<LyricLine>)

    internal suspend fun identify(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        isrc: String? = null,
    ): Hit? = BiniLyricsProvider.identifyDetailed(
        title = title,
        artist = artist,
        durationMs = durationMs,
        album = album,
        isrc = isrc,
    ).hit

    internal suspend fun lyricsFor(
        hit: Hit,
        get: suspend (String) -> String? = { url -> lyricsGet(url) },
    ): Match? = withContext(Dispatchers.IO) {
        val document = hit.lyricsUrl?.takeIf { it.isNotBlank() } ?: return@withContext null
        val ttml = get(document) ?: return@withContext null
        val lines = TtmlLyrics.parse(ttml).takeIf { it.isNotEmpty() } ?: return@withContext null
        Match(hit.isrc?.takeIf { it.isNotBlank() }, lines)
    }

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        isrc: String? = null,
    ): Match? = identify(title, artist, durationMs, album, isrc)?.let { lyricsFor(it) }

    override suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        videoId: String?,
    ): LyricsResult? = delegate.fetchLyrics(title, artist, album, durationMs, videoId)

    override suspend fun fetchDetailed(request: LyricsFetchRequest): LyricsFetchOutcome =
        delegate.fetchDetailed(request)

    @Serializable
    internal data class Response(
        val total: Int? = null,
        val source: String? = null,
        val results: List<Hit>? = null,
    )

    @Serializable
    internal data class Hit(
        @SerialName("track_name") val trackName: String? = null,
        @SerialName("artist_name") val artistName: String? = null,
        @SerialName("album_name") val albumName: String? = null,
        val duration: Int? = null,
        val isrc: String? = null,
        @SerialName("timing_type") val timingType: String? = null,
        val lyricsUrl: String? = null,
    )
}
