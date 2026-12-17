package com.gratia.music.lyrics

/**
 * Synchronization precision verified from parsed lyric content (never blindly
 * trusted from provider response flags or provider names).
 */
enum class SyncLevel(val priority: Int) {
    UNSYNCED(0),
    LINE(1),
    WORD(2),
    SYLLABLE(3)
}

/**
 * Canonical result produced by an individual [LyricsProvider].
 *
 * The trailing provenance fields default cleanly so existing test doubles remain
 * source-compatible while real providers populate full recording & format metadata.
 */
data class LyricsResult(
    val text: String,
    val syncLevel: SyncLevel,
    val providerName: String,
    val matchConfidence: Int,
    val durationDifferenceMs: Long,
    val sourceId: String = providerName.lowercase().replace(Regex("""[^a-z0-9]+"""), "_").trim('_'),
    val timingTypeLabel: String = when (syncLevel) {
        SyncLevel.SYLLABLE -> "syllable"
        SyncLevel.WORD -> "word"
        SyncLevel.LINE -> "line"
        SyncLevel.UNSYNCED -> "plain"
    },
    val matchedTitle: String? = null,
    val matchedArtist: String? = null,
    val matchedDurationMs: Long? = null,
    val matchedIsrc: String? = null,
    val matchedVideoId: String? = null,
)

/**
 * Normalized lookup request shared across all ten providers in the pipeline.
 */
data class LyricsFetchRequest(
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val videoId: String? = null,
    val searchTitle: String = LyricsMatching.forLyricsSearch(title),
    val searchArtist: String = LyricsMatching.artistForLyricsSearch(artist),
    val fetchDocument: (suspend (String) -> LyricsHttpResponse)? = null,
)

/**
 * Detailed outcome of a single provider attempt, used by [LyricsRepository] and
 * [LyricsDiagnosticManager] to log statuses, durations, rejections, and skips.
 */
data class LyricsFetchOutcome(
    val result: LyricsResult? = null,
    val httpStatus: Int? = null,
    val rejectionReason: String? = null,
    val discoveredIsrc: String? = null,
    val skipped: Boolean = false,
    val cancelled: Boolean = false,
)

interface LyricsProvider {
    val name: String
    val id: String
        get() = name.lowercase().replace(Regex("""[^a-z0-9]+"""), "_").trim('_')

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long? = null,
        videoId: String? = null,
    ): LyricsResult?

    suspend fun fetchDetailed(request: LyricsFetchRequest): LyricsFetchOutcome {
        val result = fetchLyrics(
            title = request.title,
            artist = request.artist,
            album = request.album,
            durationMs = request.durationMs,
            videoId = request.videoId,
        )
        return if (result != null) {
            LyricsFetchOutcome(result = result, httpStatus = 200)
        } else {
            LyricsFetchOutcome(result = null, rejectionReason = "NO_RESULT")
        }
    }
}
