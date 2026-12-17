package com.gratia.music.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Base64
import kotlin.math.abs

/**
 * Priority 9: **KuGou** — line-synced LRC via KuGou's 3-step unauthenticated API:
 *   1. `mobileservice.kugou.com/api/v3/search/song` -> candidate track hashes + durations
 *   2. `lyrics.kugou.com/search` -> candidate lyrics (`id`, `accesskey`) by hash (or keyword fallback)
 *   3. `lyrics.kugou.com/download` -> Base64-encoded UTF-8 LRC
 *
 * Adapted from BitChord (`KuGou.kt`, GNU GPL-3.0). Strips leading/trailing credit
 * lines and rejects instrumental placeholder notices.
 */
class KuGouProvider(
    private val songSearchUrl: String = DEFAULT_SONG_SEARCH_URL,
    private val lyricsSearchUrl: String = DEFAULT_LYRICS_SEARCH_URL,
    private val lyricsDownloadUrl: String = DEFAULT_LYRICS_DOWNLOAD_URL,
    private val httpFetch: (suspend (String) -> LyricsHttpResponse)? = null,
) : LyricsProvider {

    override val id: String = LyricsSource.KUGOU.id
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
        val fetcher: suspend (String) -> LyricsHttpResponse = { url ->
            httpFetch?.invoke(url) ?: LyricsHttp.getDetailed(url, accept = "application/json")
        }

        val keyword = buildKeyword(request.searchTitle, request.searchArtist, request.album)
        val seconds = ((request.durationMs ?: 0L) / 1000L).toInt()
        var lastStatus: Int? = null
        var lastReason: String? = null

        val songResp = searchSongs(keyword, seconds, request.title, request.durationMs, fetcher)
        lastStatus = songResp.httpStatus ?: lastStatus
        if (songResp.rejectionReason != null) lastReason = songResp.rejectionReason

        var selectedCandidate: Candidate? = null
        for (hash in songResp.hashes) {
            val candResp = searchLyrics(hash = hash, expectedDurationMs = request.durationMs, expectedTitle = request.title, fetcher = fetcher)
            lastStatus = candResp.httpStatus ?: lastStatus
            val best = candResp.candidates.firstOrNull()
            if (best != null) {
                selectedCandidate = best
                break
            }
            if (candResp.rejectionReason != null) lastReason = candResp.rejectionReason
        }

        if (selectedCandidate == null) {
            val fallbackResp = searchLyrics(
                keyword = keyword,
                seconds = seconds,
                expectedDurationMs = request.durationMs,
                expectedTitle = request.title,
                fetcher = fetcher,
            )
            lastStatus = fallbackResp.httpStatus ?: lastStatus
            selectedCandidate = fallbackResp.candidates.firstOrNull()
            if (selectedCandidate == null && fallbackResp.rejectionReason != null) {
                lastReason = fallbackResp.rejectionReason
            }
        }

        val candidate = selectedCandidate
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                rejectionReason = lastReason ?: "NO_CANDIDATE",
            )

        val dlResp = download(candidate.id, candidate.accesskey, fetcher)
        lastStatus = dlResp.httpStatus ?: lastStatus
        val rawLrc = dlResp.decodedLrc
            ?: return@withContext LyricsFetchOutcome(
                httpStatus = lastStatus,
                rejectionReason = dlResp.rejectionReason ?: "DOWNLOAD_FAILED",
            )

        val parsed = ProviderLyrics.parseTimed(
            raw = rawLrc,
            expectedDurationMs = request.durationMs,
            expectedTitle = request.title,
            expectedArtist = request.artist,
        ) ?: return@withContext LyricsFetchOutcome(
            httpStatus = lastStatus,
            rejectionReason = "INVALID_OR_EMPTY_LRC",
        )

        val candDurMs = candidate.duration?.takeIf { it > 0L }
        val durDiff = if (request.durationMs != null && request.durationMs > 0L && candDurMs != null) {
            abs(request.durationMs - candDurMs)
        } else 0L

        LyricsFetchOutcome(
            result = LyricsResult(
                text = parsed.canonicalText,
                syncLevel = SyncLevel.LINE,
                providerName = name,
                matchConfidence = 80,
                durationDifferenceMs = durDiff,
                sourceId = id,
                timingTypeLabel = "line",
                matchedTitle = candidate.song?.takeIf { it.isNotBlank() } ?: request.searchTitle,
                matchedArtist = candidate.singer?.takeIf { it.isNotBlank() } ?: request.searchArtist,
                matchedDurationMs = candDurMs ?: request.durationMs,
                matchedIsrc = request.isrc,
                matchedVideoId = request.videoId,
            ),
            httpStatus = lastStatus,
        )
    }

    private data class SongSearchOutcome(
        val hashes: List<String> = emptyList(),
        val httpStatus: Int? = null,
        val rejectionReason: String? = null,
    )

    private data class CandidateSearchOutcome(
        val candidates: List<Candidate> = emptyList(),
        val httpStatus: Int? = null,
        val rejectionReason: String? = null,
    )

    private data class DownloadOutcome(
        val decodedLrc: String? = null,
        val httpStatus: Int? = null,
        val rejectionReason: String? = null,
    )

    private suspend fun searchSongs(
        keyword: String,
        seconds: Int,
        expectedTitle: String,
        expectedDurationMs: Long?,
        fetcher: suspend (String) -> LyricsHttpResponse,
    ): SongSearchOutcome {
        val url = songSearchUrl.toHttpUrl().newBuilder()
            .addQueryParameter("version", "9108")
            .addQueryParameter("plat", "0")
            .addQueryParameter("pagesize", "8")
            .addQueryParameter("showtype", "0")
            .addQueryParameter("keyword", keyword)
            .build()
            .toString()

        val resp = fetcher(url)
        val body = resp.body ?: return SongSearchOutcome(
            httpStatus = resp.statusCode,
            rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
        )
        val decoded = runCatching { lyricsJson.decodeFromString<SearchSongResponse>(body) }
            .getOrElse { return SongSearchOutcome(httpStatus = resp.statusCode, rejectionReason = "MALFORMED_SONG_JSON") }

        val matches = decoded.data?.info.orEmpty()
            .filter { info ->
                info.hash.isNotBlank() &&
                    (seconds <= 0 || info.duration <= 0 || abs(info.duration - seconds) <= DURATION_TOLERANCE_SECONDS) &&
                    (info.songname.isNullOrBlank() || LyricsMatching.versionsMatch(expectedTitle, info.songname))
            }
            .sortedBy { info ->
                if (seconds > 0 && info.duration > 0) abs(info.duration - seconds) else 0
            }
            .map { it.hash }
        return SongSearchOutcome(
            hashes = matches,
            httpStatus = resp.statusCode,
            rejectionReason = if (matches.isEmpty()) "NO_MATCHING_SONG_HASH" else null,
        )
    }

    private suspend fun searchLyrics(
        hash: String? = null,
        keyword: String? = null,
        seconds: Int = -1,
        expectedDurationMs: Long?,
        expectedTitle: String,
        fetcher: suspend (String) -> LyricsHttpResponse,
    ): CandidateSearchOutcome {
        val builder = lyricsSearchUrl.toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("man", "yes")
            .addQueryParameter("client", "pc")
        when {
            !hash.isNullOrBlank() -> builder.addQueryParameter("hash", hash)
            !keyword.isNullOrBlank() -> {
                builder.addQueryParameter("keyword", keyword)
                if (seconds > 0) builder.addQueryParameter("duration", (seconds * 1000L).toString())
            }
            else -> return CandidateSearchOutcome(rejectionReason = "INVALID_QUERY")
        }

        val resp = fetcher(builder.build().toString())
        val body = resp.body ?: return CandidateSearchOutcome(
            httpStatus = resp.statusCode,
            rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
        )
        val decoded = runCatching { lyricsJson.decodeFromString<SearchLyricsResponse>(body) }
            .getOrElse { return CandidateSearchOutcome(httpStatus = resp.statusCode, rejectionReason = "MALFORMED_CANDIDATE_JSON") }

        val valid = decoded.candidates.filter { cand ->
            if (cand.id.isBlank() || cand.accesskey.isBlank()) return@filter false
            if (!cand.song.isNullOrBlank() && !LyricsMatching.versionsMatch(expectedTitle, cand.song)) return@filter false
            val candDur = cand.duration
            if (expectedDurationMs != null && expectedDurationMs > 0L && candDur != null && candDur > 0L) {
                abs(expectedDurationMs - candDur) <= DURATION_TOLERANCE_SECONDS * 1000L
            } else true
        }
        return CandidateSearchOutcome(
            candidates = valid,
            httpStatus = resp.statusCode,
            rejectionReason = if (valid.isEmpty()) "NO_VALID_CANDIDATES" else null,
        )
    }

    private suspend fun download(
        id: String,
        accessKey: String,
        fetcher: suspend (String) -> LyricsHttpResponse,
    ): DownloadOutcome {
        val url = lyricsDownloadUrl.toHttpUrl().newBuilder()
            .addQueryParameter("fmt", "lrc")
            .addQueryParameter("charset", "utf8")
            .addQueryParameter("client", "pc")
            .addQueryParameter("ver", "1")
            .addQueryParameter("id", id)
            .addQueryParameter("accesskey", accessKey)
            .build()
            .toString()

        val resp = fetcher(url)
        val body = resp.body ?: return DownloadOutcome(
            httpStatus = resp.statusCode,
            rejectionReason = resp.skippedReason ?: resp.errorReason ?: "HTTP_${resp.statusCode}",
        )
        val decodedResp = runCatching { lyricsJson.decodeFromString<DownloadResponse>(body) }
            .getOrElse { return DownloadOutcome(httpStatus = resp.statusCode, rejectionReason = "MALFORMED_DOWNLOAD_JSON") }
        val encoded = decodedResp.content.trim()
        if (encoded.isEmpty()) {
            return DownloadOutcome(httpStatus = resp.statusCode, rejectionReason = "EMPTY_DOWNLOAD_CONTENT")
        }
        val decodedText = runCatching {
            Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8)
        }.getOrNull() ?: return DownloadOutcome(httpStatus = resp.statusCode, rejectionReason = "INVALID_BASE64")

        val stripped = decodedText.stripCredits()
        if (stripped.isBlank() || ProviderLyrics.isInstrumentalText(stripped)) {
            return DownloadOutcome(httpStatus = resp.statusCode, rejectionReason = "INSTRUMENTAL_OR_CREDIT_ONLY")
        }
        return DownloadOutcome(decodedLrc = stripped, httpStatus = resp.statusCode)
    }

    private fun buildKeyword(title: String, artist: String, album: String?): String {
        val cleanTitle = title.stripParenthetical()
        val cleanArtist = artist.stripParenthetical()
        return buildString {
            append(cleanTitle)
            if (cleanArtist.isNotBlank()) {
                append(" - ")
                append(cleanArtist)
            }
            if (!album.isNullOrBlank()) {
                append(' ')
                append(album)
            }
        }.trim()
    }

    private fun String.stripParenthetical(): String =
        replace(Regex("""[(（].*?[)）]"""), "").trim().ifBlank { this }

    @Serializable
    private data class SearchSongResponse(val data: Data? = null) {
        @Serializable
        data class Data(val info: List<Info> = emptyList())

        @Serializable
        data class Info(
            val hash: String = "",
            val duration: Int = -1,
            val songname: String? = null,
            val singername: String? = null,
        )
    }

    @Serializable
    private data class SearchLyricsResponse(val candidates: List<Candidate> = emptyList())

    @Serializable
    private data class Candidate(
        val id: String = "",
        val accesskey: String = "",
        val duration: Long? = null,
        val song: String? = null,
        val singer: String? = null,
    )

    @Serializable
    private data class DownloadResponse(val content: String = "")

    companion object {
        const val PROVIDER_NAME = "KuGou"
        const val DEFAULT_SONG_SEARCH_URL = "https://mobileservice.kugou.com/api/v3/search/song"
        const val DEFAULT_LYRICS_SEARCH_URL = "https://lyrics.kugou.com/search"
        const val DEFAULT_LYRICS_DOWNLOAD_URL = "https://lyrics.kugou.com/download"
        private const val DURATION_TOLERANCE_SECONDS = 8

        internal fun String.stripCredits(): String {
            val lines = lineSequence().filter { STAMPED.matches(it) }.toList()
            if (lines.isEmpty()) return ""
            val headLimit = minOf(30, lines.lastIndex)
            val headCut = (headLimit downTo 0).firstOrNull { CREDIT.matches(lines[it]) }?.let { it + 1 } ?: 0
            val body = lines.drop(headCut)
            if (body.isEmpty()) return ""
            val tailLimit = minOf(30, body.lastIndex)
            val tailCut = (0..tailLimit).firstOrNull { CREDIT.matches(body[body.lastIndex - it]) }?.let { it + 1 } ?: 0
            return body.dropLast(tailCut).joinToString("\n")
        }

        private val STAMPED = Regex("""\[\d{2}:\d{2}\.\d{2,3}].*""")
        private val CREDIT = Regex(""".+][^\[]+[:：].+""")
    }
}

/** Singleton preserved for backwards compatibility cleanly delegating to [KuGouProvider]. */
object KuGou : LyricsProvider {
    private val delegate = KuGouProvider()
    override val id: String = delegate.id
    override val name: String = delegate.name

    internal fun String.stripCredits(): String = with(KuGouProvider.Companion) { this@stripCredits.stripCredits() }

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
