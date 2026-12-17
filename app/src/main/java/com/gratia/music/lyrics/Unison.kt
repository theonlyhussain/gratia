package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.abs

/**
 * Priority 6: **Unison** — community-submitted TTML, Enhanced LRC, ordinary LRC,
 * and plain lyrics at `https://unison.boidu.dev/lyrics`.
 *
 * Adapted from BitChord (`Unison.kt`, GNU GPL-3.0). Inspects `success`, `data`,
 * `format`, and `syncType`, validates metadata & parsed timestamps strictly, and
 * rejects plain unsynced entries from the timed-lyrics fallback chain.
 */
class UnisonProvider(
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val httpFetch: (suspend (String) -> LyricsHttpResponse)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.UNISON.id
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
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("song", request.searchTitle)
            .addQueryParameter("artist", request.searchArtist)
            .apply {
                if (!request.album.isNullOrBlank()) addQueryParameter("album", request.album)
                val seconds = (request.durationMs ?: 0L) / 1000L
                if (seconds > 0L) addQueryParameter("duration", seconds.toString())
            }
            .build()
            .toString()

        val resp = httpFetch?.invoke(url) ?: LyricsHttp.getDetailed(url, accept = "application/json")
        val body = resp.body
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                skipped = resp.skippedReason != null,
                rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
            )

        val decoded = runCatching { lyricsJson.decodeFromString<Response>(body) }
            .getOrElse {
                return@withContext LyricsFetchOutcome(
                    httpStatus = resp.statusCode,
                    rejectionReason = "MALFORMED_JSON",
                )
            }

        if (decoded.success != true) {
            return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "UNISON_SUCCESS_FALSE",
            )
        }

        val entry = decoded.data
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "EMPTY_DATA",
            )

        val rawLyrics = entry.lyrics?.takeIf { it.isNotBlank() }
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "EMPTY_LYRICS",
            )

        if (entry.syncType.equals("plain", ignoreCase = true)) {
            return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "PLAIN_TEXT_REJECTED",
            )
        }

        // Validate recording metadata when Unison supplies song/artist fields.
        var confidence = 85
        var durationDiff = 0L
        val candSong = entry.song?.takeIf { it.isNotBlank() }
        val candArtist = entry.artist?.takeIf { it.isNotBlank() }
        if (candSong != null && candArtist != null) {
            val verdict = LyricsMatching.evaluateMatch(
                expectedTitle = request.title,
                expectedArtist = request.artist,
                expectedAlbum = request.album,
                expectedDurationMs = request.durationMs,
                candidateTitle = candSong,
                candidateArtist = candArtist,
                candidateAlbum = entry.album,
                candidateDurationMs = null,
                maxDurationToleranceMs = 12_000L,
                allowUnstatedDuration = true,
            ) ?: return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "WRONG_RECORDING",
            )
            confidence = verdict.confidence
            durationDiff = verdict.durationDifferenceMs
        }

        val parsed = parseEntryTimed(entry, rawLyrics, request.durationMs, request.title, request.artist)
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "PLAIN_OR_UNPARSEABLE_LYRICS",
            )

        LyricsFetchOutcome(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = parsed.syncLevel,
                providerName = name,
                matchConfidence = confidence,
                durationDifferenceMs = durationDiff,
                sourceId = id,
                timingTypeLabel = when (parsed.syncLevel) {
                    SyncLevel.SYLLABLE -> "syllable"
                    SyncLevel.WORD -> "word"
                    SyncLevel.LINE -> "line"
                    SyncLevel.UNSYNCED -> "plain"
                },
                matchedTitle = candSong ?: request.searchTitle,
                matchedArtist = candArtist ?: request.searchArtist,
                matchedDurationMs = request.durationMs,
                matchedIsrc = request.isrc,
                matchedVideoId = entry.videoId ?: request.videoId,
            ),
            httpStatus = resp.statusCode,
        )
    }

    internal fun parseEntryTimed(
        entry: Entry,
        rawLyrics: String,
        expectedDurationMs: Long? = null,
        expectedTitle: String? = null,
        expectedArtist: String? = null,
    ): ProviderLyrics.ParsedTimedContent? {
        if (entry.syncType.equals("plain", ignoreCase = true)) return null

        val explicitTtml = entry.format.equals("ttml", ignoreCase = true)
        if (explicitTtml && !(rawLyrics.contains("<tt", ignoreCase = true) || rawLyrics.contains("http://www.w3.org/ns/ttml", ignoreCase = true))) {
            return null
        }

        // Rely on actual parsed lines/words rather than trusting syncType blindly.
        return ProviderLyrics.parseTimed(
            raw = rawLyrics,
            expectedDurationMs = expectedDurationMs,
            expectedTitle = expectedTitle,
            expectedArtist = expectedArtist,
        )
    }

    @Serializable
    internal data class Response(
        val success: Boolean? = null,
        val data: Entry? = null,
    )

    @Serializable
    internal data class Entry(
        val id: Long? = null,
        val videoId: String? = null,
        val song: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val lyrics: String? = null,
        val format: String? = null,
        val syncType: String? = null,
        val score: Double? = null,
        val voteCount: Int? = null,
        val confidence: String? = null,
    )

    companion object {
        const val PROVIDER_NAME = "Unison"
        const val DEFAULT_ENDPOINT = "https://unison.boidu.dev/lyrics"
    }
}
