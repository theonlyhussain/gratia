package com.gratia.music.lyrics

import com.gratia.music.provider.ytmusic.innertube.Innertube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * Priority 7: **YouTube captions** — timed transcript cues retrieved via Gratia's
 * internal InnerTube `get_transcript` flow for the exact playing `videoId`.
 *
 * Adapted from BitChord (`YouTubeLyrics.kt`, GNU GPL-3.0). Emits timed caption lines
 * (`SyncLevel.LINE`), never word-synced, and skips non-YouTube tracks cleanly.
 */
class YouTubeCaptionsProvider(
    private val transcriptFetcher: suspend (String) -> JsonObject? = { videoId ->
        Innertube.transcript(videoId)
    },
) : LyricsProvider {

    override val id: String = LyricsSource.YOUTUBE_CAPTIONS.id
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
        val vid = request.videoId?.trim().orEmpty()
        if (!YOUTUBE_ID_REGEX.matches(vid)) {
            return@withContext LyricsFetchOutcome(
                skipped = true,
                rejectionReason = "NO_VALID_VIDEO_ID",
            )
        }

        val response = try {
            transcriptFetcher(vid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            return@withContext LyricsFetchOutcome(
                rejectionReason = LyricsDiagnosticManager.sanitizeText(t.message ?: t::class.simpleName ?: "TRANSCRIPT_ERROR"),
            )
        } ?: return@withContext LyricsFetchOutcome(rejectionReason = "EMPTY_TRANSCRIPT_RESPONSE")

        val lines = parseTranscript(response, request.durationMs)
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = 200,
                rejectionReason = "NO_TRANSCRIPT_CUES",
            )

        val lrc = lines.filter { !it.isGap }.toLrc().takeIf { it.isNotBlank() }
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = 200,
                rejectionReason = "EMPTY_LRC",
            )

        LyricsFetchOutcome(
            result = LyricsResult(
                text = lrc,
                syncLevel = SyncLevel.LINE,
                providerName = name,
                matchConfidence = 80,
                durationDifferenceMs = 0L,
                sourceId = id,
                timingTypeLabel = "line",
                matchedTitle = request.title,
                matchedArtist = request.artist,
                matchedDurationMs = request.durationMs,
                matchedVideoId = vid,
            ),
            httpStatus = 200,
        )
    }

    internal fun parseTranscript(response: JsonObject, expectedDurationMs: Long? = null): List<LyricLine>? {
        val lines = response.objectsNamed("transcriptCueRenderer").mapNotNull { cue ->
            val startMs = (cue["startOffsetMs"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                ?: return@mapNotNull null
            if (startMs < 0L) return@mapNotNull null
            val durationMs = (cue["durationMs"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { it > 0L }
            val rawText = cue["cue"]?.youtubeStrings()?.joinToString(" ").orEmpty()
            val cleaned = cleanCaptionText(rawText)
            if (cleaned.isEmpty()) return@mapNotNull null
            LyricLine(
                startMs = startMs,
                text = cleaned,
                endMs = durationMs?.let { startMs + it },
            )
        }.sortedBy { it.timeMs }.toList()

        if (lines.isEmpty()) return null
        if (!LyricsValidator.validateLines(lines, expectedDurationMs)) return null
        return lines
    }

    private fun cleanCaptionText(raw: String): String {
        val stripped = raw
            .replace("\r\n", " ")
            .replace('\n', ' ')
            .trim(' ', '\t', '\n', '♪', '♫')
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (stripped.isEmpty()) return ""
        if (stripped.isBreakText()) return ""
        return stripped
    }

    companion object {
        const val PROVIDER_NAME = "YouTube captions"
        private val YOUTUBE_ID_REGEX = Regex("""[A-Za-z0-9_-]{11}""")
    }
}

internal fun JsonElement.objectsNamed(name: String): Sequence<JsonObject> = sequence {
    when (this@objectsNamed) {
        is JsonObject -> {
            for ((key, value) in this@objectsNamed) {
                if (key == name && value is JsonObject) yield(value)
                yieldAll(value.objectsNamed(name))
            }
        }
        is JsonArray -> {
            for (value in this@objectsNamed) {
                yieldAll(value.objectsNamed(name))
            }
        }
        else -> Unit
    }
}

internal fun JsonElement.youtubeStrings(): List<String> = when (this) {
    is JsonPrimitive -> contentOrNull?.let(::listOf).orEmpty()
    is JsonArray -> flatMap { it.youtubeStrings() }
    is JsonObject -> {
        val direct = (this["text"] as? JsonPrimitive)?.contentOrNull
            ?: (this["simpleText"] as? JsonPrimitive)?.contentOrNull
        direct?.let(::listOf) ?: values.flatMap { it.youtubeStrings() }
    }
}
