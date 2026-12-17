package com.gratia.music.lyrics

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/**
 * Apple Music TTML lyrics via iTunes catalog lookup + Paxsenix Apple Music endpoint.
 *
 * Strictly validates every iTunes search candidate against expected title, version tags,
 * artist overlap, and duration before requesting TTML, and validates the parsed TTML
 * document before returning a result.
 */
class LyricsifyProvider(
    private val httpGet: suspend (String) -> String? = { url -> lyricsGet(url) },
) : LyricsProvider {
    override val name = "Lyricsify"
    private val TAG = "LyricsifyProvider"

    override suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        videoId: String?,
    ): LyricsResult? = withContext(Dispatchers.IO) {
        try {
            val cleanTitle = LyricsMatching.forLyricsSearch(title)
            val cleanArtist = LyricsMatching.artistForLyricsSearch(artist)
            val query = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ").trim()
            if (query.isEmpty()) return@withContext null

            val searchUrl = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("term", query)
                .addQueryParameter("limit", "10")
                .addQueryParameter("entity", "song")
                .build()
                .toString()

            val searchResponse = httpGet(searchUrl) ?: return@withContext null
            val results = JSONObject(searchResponse).optJSONArray("results") ?: return@withContext null

            var bestTrackId: Long? = null
            var bestVerdict: LyricsMatching.MatchVerdict? = null

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val trackId = item.optLong("trackId", -1L).takeIf { it > 0L } ?: continue
                val candTitle = item.optString("trackName", "").takeIf { it.isNotBlank() } ?: continue
                val candArtist = item.optString("artistName", "").takeIf { it.isNotBlank() } ?: continue
                val candAlbum = item.optString("collectionName", "").takeIf { it.isNotBlank() }
                val candDurationMs = item.optLong("trackTimeMillis", 0L).takeIf { it > 0L }

                val verdict = LyricsMatching.evaluateMatch(
                    expectedTitle = title,
                    expectedArtist = artist,
                    expectedAlbum = album,
                    expectedDurationMs = durationMs,
                    candidateTitle = candTitle,
                    candidateArtist = candArtist,
                    candidateAlbum = candAlbum,
                    candidateDurationMs = candDurationMs,
                    maxDurationToleranceMs = 10_000L,
                    allowUnstatedDuration = true,
                ) ?: continue

                if (bestVerdict == null ||
                    verdict.durationDifferenceMs < bestVerdict.durationDifferenceMs ||
                    (verdict.durationDifferenceMs == bestVerdict.durationDifferenceMs && verdict.confidence > bestVerdict.confidence)
                ) {
                    bestVerdict = verdict
                    bestTrackId = trackId
                }
            }

            val resolvedId = bestTrackId ?: return@withContext null
            val verdict = bestVerdict ?: return@withContext null

            val lyricsUrl = "https://lyrics.paxsenix.org/apple-music/lyrics".toHttpUrl().newBuilder()
                .addQueryParameter("id", resolvedId.toString())
                .addQueryParameter("ttml", "true")
                .build()
                .toString()

            val response = httpGet(lyricsUrl)?.takeIf { it.isNotBlank() } ?: return@withContext null
            val rawCandidate = extractTtmlPayload(response) ?: return@withContext null

            val candidate = LyricsResult(
                text = rawCandidate,
                syncLevel = SyncLevel.SYLLABLE,
                providerName = name,
                matchConfidence = verdict.confidence,
                durationDifferenceMs = verdict.durationDifferenceMs,
            )
            LyricsValidator.validateAndNormalizeResult(candidate, durationMs)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching from LyricsifyProvider", e)
            null
        }
    }

    private fun extractTtmlPayload(response: String): String? {
        val trimmed = response.trim()
        if (trimmed.contains("<tt") || trimmed.contains("ttm:")) {
            if (!trimmed.startsWith("{")) return trimmed
        }
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            val content = obj.optString("content", "").trim()
            if (content.contains("<tt") || content.contains("<body>")) return content
            val ttml = obj.optString("ttml", "").trim()
            if (ttml.contains("<tt") || ttml.contains("<body>")) return ttml
        }
        return null
    }
}
