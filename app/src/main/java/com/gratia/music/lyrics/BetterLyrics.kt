package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Priority 3: **BetterLyrics** — word/syllable Apple TTML hosted at `lyrics-api.boidu.dev/getLyrics`.
 * Adapted from BitChord (`BetterLyrics.kt`, GNU GPL-3.0).
 */
class BetterLyricsProvider(
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val httpFetch: (suspend (String) -> LyricsHttpResponse)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.BETTER_LYRICS.id
    override val name: String = LyricsSource.BETTER_LYRICS.label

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

        val parsed = ProviderLyrics.parseTimed(
            raw = body,
            expectedDurationMs = request.durationMs,
        ) ?: return@withContext LyricsFetchOutcome(
            httpStatus = resp.statusCode,
            rejectionReason = "UNPARSEABLE_OR_PLAIN_OR_INVALID",
        )

        LyricsFetchOutcome(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = parsed.syncLevel,
                providerName = name,
                matchConfidence = 90,
                durationDifferenceMs = 0L,
                sourceId = id,
                timingTypeLabel = when (parsed.syncLevel) {
                    SyncLevel.SYLLABLE -> "syllable"
                    SyncLevel.WORD -> "word"
                    SyncLevel.LINE -> "line"
                    SyncLevel.UNSYNCED -> "plain"
                },
                matchedTitle = request.searchTitle,
                matchedArtist = request.searchArtist,
                matchedDurationMs = request.durationMs,
                matchedIsrc = request.isrc,
                matchedVideoId = request.videoId,
            ),
            httpStatus = resp.statusCode,
        )
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://lyrics-api.boidu.dev/getLyrics"
    }
}

/** Singleton preserved for backwards compatibility with callers referencing `BetterLyrics`. */
object BetterLyrics : LyricsProvider {
    private val delegate = BetterLyricsProvider()
    override val id: String = delegate.id
    override val name: String = delegate.name

    override suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        videoId: String?,
    ): LyricsResult? = delegate.fetchLyrics(title, artist, album, durationMs, videoId)

    override suspend fun fetchDetailed(request: LyricsFetchRequest): LyricsFetchOutcome =
        delegate.fetchDetailed(request)
}
