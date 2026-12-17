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
 * Priority 8: **YouTube Music** — fetches the exact playing video's `next` response,
 * resolves its Lyrics `tabRenderer.browseEndpoint`, requests mobile `ANDROID_MUSIC`
 * browse (`timedLyricsData`), and falls back cleanly only as a timed line-synced result
 * (plain web/mobile `musicDescriptionShelfRenderer` is excluded from the timed chain).
 *
 * Adapted from BitChord (`YouTubeLyrics.kt`, GNU GPL-3.0).
 */
class YouTubeMusicLyricsProvider(
    private val nextFetcher: suspend (String) -> JsonObject? = { videoId -> Innertube.next(videoId) },
    private val mobileBrowseFetcher: suspend (String, String?) -> JsonObject? = { browseId, params ->
        Innertube.browseMobile(browseId, params)
    },
    private val webBrowseFetcher: suspend (String, String?) -> JsonObject? = { browseId, params ->
        Innertube.browse(browseId, params)
    },
) : LyricsProvider {

    override val id: String = LyricsSource.YOUTUBE_MUSIC.id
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

    suspend fun fetchLyricsForVideo(videoId: String, durationMs: Long? = null): LyricsResult? =
        fetchDetailed(
            LyricsFetchRequest(
                title = "",
                artist = "",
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

        val next = try {
            nextFetcher(vid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            return@withContext LyricsFetchOutcome(
                rejectionReason = LyricsDiagnosticManager.sanitizeText(t.message ?: t::class.simpleName ?: "NEXT_ERROR"),
            )
        } ?: return@withContext LyricsFetchOutcome(rejectionReason = "EMPTY_NEXT_RESPONSE")

        val endpoint = findLyricsBrowseEndpoint(next)
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = 200,
                rejectionReason = "NO_LYRICS_TAB",
            )

        val browseId = (endpoint["browseId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = 200,
                rejectionReason = "MISSING_LYRICS_BROWSE_ID",
            )
        val params = (endpoint["params"] as? JsonPrimitive)?.contentOrNull

        val mobilePage = try {
            mobileBrowseFetcher(browseId, params)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

        val timedLines = mobilePage?.let { parseTimedLyrics(it, request.durationMs) }
        if (!timedLines.isNullOrEmpty()) {
            val lrc = timedLines.filter { !it.isGap }.toLrc().takeIf { it.isNotBlank() }
            if (lrc != null) {
                return@withContext LyricsFetchOutcome(
                    result = LyricsResult(
                        text = lrc,
                        syncLevel = SyncLevel.LINE,
                        providerName = name,
                        matchConfidence = 92,
                        durationDifferenceMs = 0L,
                        sourceId = id,
                        timingTypeLabel = "line",
                        matchedTitle = request.title.takeIf { it.isNotBlank() },
                        matchedArtist = request.artist.takeIf { it.isNotBlank() },
                        matchedDurationMs = request.durationMs,
                        matchedVideoId = vid,
                    ),
                    httpStatus = 200,
                )
            }
        }

        // Plain description shelf fallback is ONLY reported as plain text when explicitly asked
        // outside the timed-lyrics fallback chain; never pretend plain text is timed lyrics.
        val hasPlainMobile = mobilePage?.let(::parsePlainShelfText)?.isNotBlank() == true
        val hasPlainWeb = if (!hasPlainMobile) {
            runCatching { webBrowseFetcher(browseId, params) }.getOrNull()?.let(::parsePlainShelfText)?.isNotBlank() == true
        } else {
            false
        }

        LyricsFetchOutcome(
            httpStatus = 200,
            rejectionReason = if (hasPlainMobile || hasPlainWeb) "PLAIN_SHELF_REJECTED" else "NO_TIMED_LYRICS_DATA",
        )
    }

    /**
     * Explicit helper for callers outside the timed-lyrics priority chain that accept
     * plain description-shelf text when synced lyrics do not exist.
     */
    suspend fun fetchPlainFallbackText(videoId: String): String? = withContext(Dispatchers.IO) {
        if (!YOUTUBE_ID_REGEX.matches(videoId.trim())) return@withContext null
        val next = runCatching { nextFetcher(videoId.trim()) }.getOrNull() ?: return@withContext null
        val endpoint = findLyricsBrowseEndpoint(next) ?: return@withContext null
        val browseId = (endpoint["browseId"] as? JsonPrimitive)?.contentOrNull ?: return@withContext null
        val params = (endpoint["params"] as? JsonPrimitive)?.contentOrNull
        val mobile = runCatching { mobileBrowseFetcher(browseId, params) }.getOrNull()
        mobile?.let(::parsePlainShelfText)
            ?: runCatching { webBrowseFetcher(browseId, params) }.getOrNull()?.let(::parsePlainShelfText)
    }

    internal fun findLyricsBrowseEndpoint(next: JsonObject): JsonObject? =
        next.objectsNamed("tabRenderer")
            .firstOrNull { tab -> tab.youtubeStrings().any { it.equals("Lyrics", ignoreCase = true) } }
            ?.objectsNamed("browseEndpoint")?.firstOrNull()
            ?: next.objectsNamed("tabRenderer").drop(1).firstNotNullOfOrNull { tab ->
                tab.objectsNamed("browseEndpoint").firstOrNull()
            }

    internal fun parseTimedLyrics(page: JsonObject, expectedDurationMs: Long? = null): List<LyricLine>? {
        val data = findArray(page, "timedLyricsData") ?: return null
        val lines = data.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val rawText = (obj["lyricLine"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (rawText.isEmpty() || rawText.isBreakText()) return@mapNotNull null
            val cue = obj["cueRange"] as? JsonObject ?: return@mapNotNull null
            val start = (cue["startTimeMilliseconds"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                ?: return@mapNotNull null
            if (start < 0L) return@mapNotNull null
            val end = (cue["endTimeMilliseconds"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                ?.takeIf { it > start }
            LyricLine(startMs = start, text = rawText, endMs = end)
        }.sortedBy { it.timeMs }.toList()
        if (lines.isEmpty()) return null
        if (!LyricsValidator.validateLines(lines, expectedDurationMs)) return null
        return lines
    }

    internal fun parsePlainShelfText(page: JsonObject): String? {
        val shelf = page.objectsNamed("musicDescriptionShelfRenderer").firstOrNull() ?: return null
        val raw = shelf["description"]?.youtubeStrings()?.joinToString("")?.trim().orEmpty()
        return raw.takeIf { it.isNotBlank() }
    }

    private fun findArray(element: JsonElement, name: String): JsonArray? = when (element) {
        is JsonObject -> (element[name] as? JsonArray) ?: element.values.firstNotNullOfOrNull { findArray(it, name) }
        is JsonArray -> element.firstNotNullOfOrNull { findArray(it, name) }
        else -> null
    }

    companion object {
        const val PROVIDER_NAME = "YouTube Music"
        private val YOUTUBE_ID_REGEX = Regex("""[A-Za-z0-9_-]{11}""")
    }
}
