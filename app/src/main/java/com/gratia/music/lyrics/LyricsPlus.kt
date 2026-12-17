package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Adapter for LyricsPlus v2 syllable-synced JSON endpoints.
 *
 * Disabled by default in automatic lookup because community mirrors can be
 * rate-limited or unavailable. When invoked:
 * - Queries sequentially (no uncontrolled mirror racing) with bounded timeouts.
 * - Validates returned recording metadata against title, artist, version, and duration.
 * - Parses millisecond `time` / `duration` fields explicitly via [SyllableRuns]
 *   and converts the validated structure into canonical Enhanced LRC / LRC before
 *   returning — raw provider JSON is never handed to the database or player UI.
 */
object LyricsPlus : LyricsProvider {

    override val id: String = LyricsSource.LYRICS_PLUS.id
    override val name = "LyricsPlus"

    private val MIRRORS = listOf(
        "https://lyricsplus.binimum.org",
        "https://lyricsplus.atomix.one",
        "https://lyricsplus.prjktla.my.id",
        "https://lyricsplus.prjktla.workers.dev",
        "https://lyricsplus-seven.vercel.app",
        "https://lyrics-plus-backend.vercel.app",
    )

    private const val DURATION_TOLERANCE_MS = 10_000L

    private val lastGood = AtomicReference<String?>(null)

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

    override suspend fun fetchDetailed(request: LyricsFetchRequest): LyricsFetchOutcome =
        fetchDetailedWithClient(
            title = request.title,
            artist = request.artist,
            album = request.album,
            durationMs = request.durationMs,
            isrc = request.isrc,
            videoId = request.videoId,
            hostsOverride = null,
            httpFetch = { url -> LyricsHttp.getDetailed(url, accept = "application/json") },
        )

    internal suspend fun fetchWithClient(
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long? = null,
        hostsOverride: List<String>? = null,
        httpGet: suspend (String) -> String?,
    ): LyricsResult? = fetchDetailedWithClient(
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        isrc = null,
        videoId = null,
        hostsOverride = hostsOverride,
        httpFetch = { url ->
            val start = System.currentTimeMillis()
            val body = runCatching { httpGet(url) }.getOrNull()
            when {
                body == null -> LyricsHttpResponse(statusCode = 404, durationMs = System.currentTimeMillis() - start, errorReason = "MIRROR_ERROR")
                body.isBlank() -> LyricsHttpResponse(statusCode = 200, durationMs = System.currentTimeMillis() - start, errorReason = "EMPTY_BODY")
                else -> LyricsHttpResponse(statusCode = 200, body = body, durationMs = System.currentTimeMillis() - start)
            }
        },
    ).result

    private suspend fun fetchDetailedWithClient(
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long? = null,
        isrc: String? = null,
        videoId: String? = null,
        hostsOverride: List<String>? = null,
        httpFetch: suspend (String) -> LyricsHttpResponse,
    ): LyricsFetchOutcome = withContext(Dispatchers.IO) {
        val baseHosts = hostsOverride ?: orderedMirrors()
        val queryTitle = LyricsMatching.forLyricsSearch(title)
        val queryArtist = LyricsMatching.artistForLyricsSearch(artist)
        var lastStatus: Int? = null
        var lastReason: String? = null

        for (host in baseHosts) {
            val trimmedHost = host.trimEnd('/')
            val url = "$trimmedHost/v2/lyrics/get".toHttpUrl().newBuilder()
                .addQueryParameter("title", queryTitle)
                .addQueryParameter("artist", queryArtist)
                .apply {
                    val seconds = (durationMs ?: 0L) / 1000L
                    if (seconds > 0L) addQueryParameter("duration", seconds.toString())
                    if (!album.isNullOrBlank()) addQueryParameter("album", album)
                    if (!isrc.isNullOrBlank()) addQueryParameter("isrc", isrc.trim().uppercase())
                }
                .build()
                .toString()

            val resp = runCatching { httpFetch(url) }.getOrElse { err ->
                if (err is kotlin.coroutines.cancellation.CancellationException) throw err
                LyricsHttpResponse(statusCode = -1, errorReason = err::class.simpleName ?: "MIRROR_ERROR")
            }
            lastStatus = resp.statusCode
            val body = resp.body
            if (body == null) {
                lastReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}"
                continue
            }

            val parsed = parseAndNormalize(
                rawJson = body,
                expectedTitle = title,
                expectedArtist = artist,
                expectedAlbum = album,
                expectedDurationMs = durationMs,
            )
            if (parsed != null) {
                if (hostsOverride == null) lastGood.set(trimmedHost)
                return@withContext LyricsFetchOutcome(
                    result = parsed.copy(
                        sourceId = id,
                        matchedIsrc = isrc,
                        matchedVideoId = videoId,
                    ),
                    httpStatus = resp.statusCode,
                )
            }
            lastReason = "INVALID_OR_UNPARSEABLE_OR_MISMATCH"
        }
        LyricsFetchOutcome(
            httpStatus = lastStatus,
            rejectionReason = lastReason ?: "ALL_MIRRORS_FAILED",
        )
    }

    internal fun parseAndNormalize(
        rawJson: String,
        expectedTitle: String,
        expectedArtist: String,
        expectedAlbum: String?,
        expectedDurationMs: Long?,
    ): LyricsResult? {
        val response = runCatching { lyricsJson.decodeFromString<Response>(rawJson) }.getOrNull()
            ?: return null

        val metaDurationMs = response.metadata?.resolvedDurationMs()
        val diffMs = if (expectedDurationMs != null && expectedDurationMs > 0L &&
            metaDurationMs != null && metaDurationMs > 0L
        ) {
            val diff = abs(expectedDurationMs - metaDurationMs)
            if (diff > DURATION_TOLERANCE_MS) return null
            diff
        } else {
            0L
        }

        val metaTitle = response.metadata?.title?.takeIf { it.isNotBlank() }
        val metaArtist = response.metadata?.artist?.takeIf { it.isNotBlank() }
        if (metaTitle != null && metaArtist != null) {
            LyricsMatching.evaluateMatch(
                expectedTitle = expectedTitle,
                expectedArtist = expectedArtist,
                expectedAlbum = expectedAlbum,
                expectedDurationMs = expectedDurationMs,
                candidateTitle = metaTitle,
                candidateArtist = metaArtist,
                candidateAlbum = response.metadata.album,
                candidateDurationMs = metaDurationMs,
                maxDurationToleranceMs = DURATION_TOLERANCE_MS,
                allowUnstatedDuration = true,
            ) ?: return null
        } else if (metaTitle != null && LyricsMatching.coreTitle(metaTitle) != LyricsMatching.coreTitle(expectedTitle)) {
            return null
        }

        val lines = parseResponseLines(response).takeIf {
            LyricsValidator.validateLines(it, expectedDurationMs)
        } ?: return null

        val hasWords = lines.any { !it.isGap && it.words.isNotEmpty() }
        val canonicalText = if (hasWords) {
            lines.toEnhancedLrc()
        } else {
            lines.toLrc()
        }
        if (canonicalText.isBlank()) return null

        val verifiedDoc = LyricsParser.parse(canonicalText)
        val sync = when (verifiedDoc) {
            is LyricsDocument.WordSynced ->
                if (verifiedDoc.quality == LyricsQuality.SYLLABLE_SYNCED) SyncLevel.SYLLABLE else SyncLevel.WORD
            is LyricsDocument.LineSynced -> SyncLevel.LINE
            is LyricsDocument.Plain -> return null
        }

        return LyricsResult(
            text = canonicalText,
            syncLevel = sync,
            providerName = name,
            matchConfidence = if (metaTitle != null && metaArtist != null) 88 else 78,
            durationDifferenceMs = diffMs,
            sourceId = id,
            timingTypeLabel = when (sync) {
                SyncLevel.SYLLABLE -> "syllable"
                SyncLevel.WORD -> "word"
                SyncLevel.LINE -> "line"
                SyncLevel.UNSYNCED -> "plain"
            },
            matchedTitle = metaTitle ?: expectedTitle,
            matchedArtist = metaArtist ?: expectedArtist,
            matchedDurationMs = metaDurationMs,
        )
    }

    internal fun parseResponseLines(response: Response): List<LyricLine> {
        val rawLines = response.lyrics.orEmpty()
        if (rawLines.isEmpty()) return emptyList()

        val parsed = ArrayList<LyricLine>(rawLines.size)
        for (line in rawLines) {
            val lineStartMs = line.time ?: return emptyList()
            if (lineStartMs < 0L) return emptyList()
            val lineDurationMs = line.duration
            if (lineDurationMs != null && lineDurationMs < 0L) return emptyList()

            val syllabus = line.syllabus.orEmpty()
            val words = if (syllabus.isNotEmpty()) {
                val runs = syllabus.mapNotNull { syl ->
                    val rawText = syl.text ?: return@mapNotNull null
                    val sylStart = syl.time ?: return@mapNotNull null
                    val sylDur = syl.duration ?: 0L
                    if (sylStart < 0L || sylDur < 0L) return emptyList()
                    TimedRun(
                        startMs = sylStart,
                        endMs = sylStart + sylDur,
                        raw = rawText,
                    )
                }
                if (runs.isEmpty() && line.text.isNullOrBlank()) return emptyList()
                SyllableRuns.wordsFromRuns(runs, spacingIsExplicit = true)
            } else {
                emptyList()
            }

            val resolvedEndMs = when {
                lineDurationMs != null && lineDurationMs > 0L -> lineStartMs + lineDurationMs
                words.isNotEmpty() -> words.last().endMs
                else -> null
            }

            val lineText = when {
                !line.text.isNullOrBlank() -> line.text.trim()
                words.isNotEmpty() -> words.joinToString(" ") { it.text }
                else -> continue
            }

            parsed += LyricLine(
                startMs = if (words.isNotEmpty()) minOf(lineStartMs, words.first().startMs) else lineStartMs,
                text = lineText,
                words = words,
                endMs = resolvedEndMs,
            )
        }

        return parsed.sortedBy { it.startMs }
    }

    private fun orderedMirrors(): List<String> =
        lastGood.get()?.let { preferred ->
            listOf(preferred) + MIRRORS.filterNot { it == preferred }
        } ?: MIRRORS

    @Serializable
    internal data class Response(
        val type: String? = null,
        val lyrics: List<Line>? = null,
        val metadata: Metadata? = null,
    )

    @Serializable
    internal data class Metadata(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long? = null,
        val duration: Double? = null,
        val agents: Map<String, Agent>? = null,
    ) {
        fun resolvedDurationMs(): Long? = when {
            durationMs != null && durationMs > 0L -> durationMs
            duration != null && duration > 0.0 -> {
                // In LyricsPlus v2 metadata, `duration` is reported in seconds (or ms if explicitly >= 1000? No: check `durationMs` vs `duration`).
                // Prefer `durationMs`; if only `duration` float exists, values <= 3600s are seconds when paired without Ms suffix.
                if (duration > 3600.0) duration.toLong() else (duration * 1000.0).toLong()
            }
            else -> null
        }
    }

    @Serializable
    internal data class Agent(
        val type: String? = null,
        val alias: String? = null,
    )

    @Serializable
    internal data class Line(
        val time: Long? = null,
        val duration: Long? = null,
        val text: String? = null,
        @SerialName("syllabus") val syllabus: List<Syllable>? = null,
        val element: JsonElement? = null,
    )

    @Serializable
    internal data class Syllable(
        val time: Long? = null,
        val duration: Long? = null,
        val text: String? = null,
    )
}
