package com.gratia.music.data.scan

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Result from a Deezer track search containing cover art URL and genre.
 */
data class DeezerTrackResult(
    val coverUrl: String?,
    val genre: String?
)

object CoverArtFetcher {
    private const val TAG = "CoverArtFetcher"

    /**
     * Searches Deezer API with version/artist/album/duration/ISRC verification.
     * Returns a [DeezerTrackResult] with high-res cover art URL and optional genre, or null.
     */
    fun searchDeezer(
        artist: String,
        title: String,
        album: String? = null,
        isrc: String? = null,
        durationMs: Long? = null,
        includeGenre: Boolean = true,
    ): DeezerTrackResult? {
        try {
            val cleanTitle = cleanSearchTerm(title)
            val cleanArtist = cleanSearchTerm(artist)
            if (cleanTitle.isEmpty()) return null

            val spec = com.gratia.music.artwork.ArtworkRequestSpec(
                entityType = com.gratia.music.artwork.ArtworkEntityType.TRACK,
                title = cleanTitle,
                artist = cleanArtist.takeUnless { it.equals("unknown artist", ignoreCase = true) },
                album = album,
                isrc = isrc,
                durationMs = durationMs,
                quality = com.gratia.music.artwork.ArtworkQuality.FULL,
                allowExternalEnrichment = true,
            )
            val candidates = kotlinx.coroutines.runBlocking {
                com.gratia.music.artwork.DeezerArtworkProvider().resolveCandidates(spec)
            }
            val best = candidates.firstOrNull() ?: return null
            val genre = if (includeGenre) fetchGenreFromAlbumId(best.externalAlbumId) else null
            return DeezerTrackResult(best.resolvedUrl, genre)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch from Deezer: ${e.message}")
        }
        return null
    }

    /**
     * Legacy function for backward compatibility — returns just the cover URL.
     */
    fun searchDeezerArt(artist: String, title: String): String? {
        return searchDeezer(artist, title, includeGenre = false)?.coverUrl
    }

    /**
     * Searches Deezer API for the given artist with strict name matching and returns their picture_xl URL.
     */
    fun searchDeezerArtist(artistName: String): String? {
        try {
            val cleanArtist = cleanSearchTerm(artistName)
            if (cleanArtist.isEmpty() || cleanArtist.equals("unknown artist", ignoreCase = true)) return null
            val resolved = kotlinx.coroutines.runBlocking {
                com.gratia.music.artwork.ArtworkResolver.default.resolve(
                    com.gratia.music.artwork.ArtworkRequestSpec(
                        entityType = com.gratia.music.artwork.ArtworkEntityType.ARTIST,
                        artist = cleanArtist,
                        title = cleanArtist,
                        quality = com.gratia.music.artwork.ArtworkQuality.FULL,
                        allowExternalEnrichment = true,
                    )
                )
            }
            return resolved?.resolvedUrl
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch artist from Deezer: ${e.message}")
        }
        return null
    }

    private fun fetchGenreFromAlbumId(albumId: Long?): String? {
        if (albumId == null || albumId <= 0L) return null
        return try {
            val albumUrl = URL("https://api.deezer.com/album/$albumId")
            val conn = albumUrl.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000

            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                val albumJson = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val genres = albumJson.optJSONObject("genres")
                val genreData = genres?.optJSONArray("data")
                if (genreData != null && genreData.length() > 0) {
                    val firstGenre = genreData.getJSONObject(0)
                    val genreName = firstGenre.optString("name")
                    genreName.ifBlank { null }
                } else null
            } else null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch genre: ${e.message}")
            null
        }
    }

    private fun cleanSearchTerm(term: String): String {
        return term.replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("\\[.*?\\]"), "")
            .trim()
    }
}
