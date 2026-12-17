package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Priority 4: **BetterLyrics Portato** — QQ Music karaoke timings exposed via
 * `https://lyrics-api.boidu.dev/qq/getLyrics`.
 *
 * Adapted from BitChord (`BetterLyrics.kt` `portato` & `ProviderLyrics.kt` `KaraokeLrc`,
 * GNU GPL-3.0). Handles JSON `{"lyrics": "..."}` envelopes containing `<QrcInfos>` XML
 * with `[lineStartMs,lineDurMs]word(startMs,durMs)...` karaoke runs, strips leading
 * credit banners, and rejects instrumental notices and conflicting versions.
 */
class BetterLyricsPortatoProvider(
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val httpFetch: (suspend (String) -> LyricsHttpResponse)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.BETTER_LYRICS_PORTATO.id
    override val name: String = PROVIDER_NAME // "BetterLyrics Portato"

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
            .addQueryParameter("s", request.searchTitle)
            .addQueryParameter("a", request.searchArtist)
            .apply {
                val seconds = (request.durationMs ?: 0L) / 1000L
                if (seconds > 0L) addQueryParameter("d", seconds.toString())
                if (!request.album.isNullOrBlank()) addQueryParameter("al", request.album)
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

        val unwrapped = ProviderLyrics.unwrap(body)
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "EMPTY_OR_MALFORMED_PAYLOAD",
            )

        // Check [ti:...] version modifier parity when QRC embeds title metadata.
        val embeddedTitle = TI_TAG.find(unwrapped)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        if (embeddedTitle != null && !LyricsMatching.versionsMatch(request.title, embeddedTitle)) {
            return@withContext LyricsFetchOutcome(
                httpStatus = resp.statusCode,
                rejectionReason = "WRONG_RECORDING_VERSION",
            )
        }

        val parsed = ProviderLyrics.parseTimed(
            raw = unwrapped,
            expectedDurationMs = request.durationMs,
            expectedTitle = request.title,
            expectedArtist = request.artist,
        ) ?: return@withContext LyricsFetchOutcome(
            httpStatus = resp.statusCode,
            rejectionReason = "UNPARSEABLE_QRC_OR_NO_TIMED_LINES",
        )

        val embeddedArtist = AR_TAG.find(unwrapped)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        LyricsFetchOutcome(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = parsed.syncLevel,
                providerName = name,
                matchConfidence = 88,
                durationDifferenceMs = 0L,
                sourceId = id,
                timingTypeLabel = when (parsed.syncLevel) {
                    SyncLevel.SYLLABLE -> "syllable"
                    SyncLevel.WORD -> "word"
                    SyncLevel.LINE -> "line"
                    SyncLevel.UNSYNCED -> "plain"
                },
                matchedTitle = embeddedTitle ?: request.searchTitle,
                matchedArtist = embeddedArtist ?: request.searchArtist,
                matchedDurationMs = request.durationMs,
                matchedIsrc = request.isrc,
                matchedVideoId = request.videoId,
            ),
            httpStatus = resp.statusCode,
        )
    }

    companion object {
        const val PROVIDER_NAME = "BetterLyrics Portato"
        const val DEFAULT_ENDPOINT = "https://lyrics-api.boidu.dev/qq/getLyrics"
        private val TI_TAG = Regex("""\[ti:([^]\r\n]+)]""", RegexOption.IGNORE_CASE)
        private val AR_TAG = Regex("""\[ar:([^]\r\n]+)]""", RegexOption.IGNORE_CASE)
    }
}
