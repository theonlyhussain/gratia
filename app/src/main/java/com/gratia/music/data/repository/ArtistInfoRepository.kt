package com.gratia.music.data.repository

import android.util.Log
import com.gratia.music.data.network.WikipediaFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import com.gratia.music.GratiaApp
import com.gratia.music.data.SettingsDataStore

data class ArtistInfo(
    val name: String,
    val pictureUrl: String?,
    /**
     * Deezer's follower count — null when the catalogue didn't state one or
     * the lookup failed. The metric and the biography fail independently
     * (artist spec 4): a bio without a count is shown, a count without a bio
     * is shown, and neither is ever substituted for the other.
     */
    val fanCount: Int?,
    val isVerified: Boolean,
    val biography: String?
)

data class ContributorInfo(
    val id: Long,
    val name: String,
    val pictureUrl: String?,
    val role: String
)

object ArtistInfoRepository {
    private const val TAG = "ArtistInfoRepository"

    suspend fun getArtistInfo(artistName: String): ArtistInfo? = withContext(Dispatchers.IO) {
        if (com.gratia.music.utils.ArtistParser.isUnknownArtistName(artistName)) return@withContext null

        val context = GratiaApp.instance.applicationContext
        val cacheDir = File(context.filesDir, "artist_info_cache")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        
        val safeName = artistName.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cacheFile = File(cacheDir, "$safeName.json")
        var cachedInfo: ArtistInfo? = null
        if (cacheFile.exists()) {
            try {
                val json = JSONObject(cacheFile.readText())
                cachedInfo = ArtistInfo(
                    name = json.optString("name", artistName),
                    pictureUrl = if (json.has("pictureUrl") && !json.isNull("pictureUrl")) json.getString("pictureUrl") else null,
                    // 0 was written by builds that conflated "no data" with a
                    // real zero — a count of nothing was never stated.
                    fanCount = json.optInt("fanCount", 0).takeIf { it > 0 },
                    isVerified = json.optBoolean("isVerified", false),
                    biography = if (json.has("biography") && !json.isNull("biography")) json.getString("biography") else null
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse cache: ${e.message}")
            }
        }
        
        val settings = SettingsDataStore(context)
        val onlineEnabled = settings.onlineDataEnabledFlow.first()
        val isOnline = com.gratia.music.data.network.NetworkMonitor.isOnline.value

        if (!onlineEnabled || !isOnline) {
            return@withContext cachedInfo
        }

        var info = cachedInfo

        // The Deezer lookup answers name, picture and the followers metric.
        // Its failure must not take the biography with it (artist spec 4), so
        // Wikipedia runs regardless and the pieces merge independently.
        try {
            val encodedQuery = URLEncoder.encode(artistName, "UTF-8")
            val urlString = "https://api.deezer.com/search/artist?q=$encodedQuery&limit=10"
            
            val url = URL(urlString)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000

            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val dataArray = json.optJSONArray("data")
                
                if (dataArray != null && dataArray.length() > 0) {
                    var bestObj: JSONObject? = null
                    var bestScore = -1f
                    for (i in 0 until dataArray.length()) {
                        val cand = dataArray.optJSONObject(i) ?: continue
                        val candName = cand.optString("name", "")
                        val match = com.gratia.music.artwork.ArtworkTrackMatcher.matchArtist(artistName, candName)
                        val pic = cand.optString("picture_xl", "").ifEmpty { cand.optString("picture_big", "") }
                        val validPicScore = if (com.gratia.music.artwork.DeezerArtworkProvider.isValidDeezerCoverUrl(pic)) 0.05f else 0f
                        val score = match.confidence + validPicScore
                        if (match.accepted && score > bestScore) {
                            bestScore = score
                            bestObj = cand
                        }
                    }
                    val chosen = bestObj
                    if (chosen != null) {
                        val name = chosen.optString("name", artistName)
                        val pictureXl = chosen.optString("picture_xl", "")
                            .takeIf { com.gratia.music.artwork.DeezerArtworkProvider.isValidDeezerCoverUrl(it) }
                            ?: chosen.optString("picture_medium", "")
                                .takeIf { com.gratia.music.artwork.DeezerArtworkProvider.isValidDeezerCoverUrl(it) }
                        val nbFan = chosen.optInt("nb_fan", 0).takeIf { it > 0 }
                        val isVerified = (nbFan ?: 0) > 1000

                        info = ArtistInfo(
                            name = name,
                            pictureUrl = pictureXl,
                            fanCount = nbFan,
                            isVerified = isVerified,
                            biography = null
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch artist info: ${e.message}")
        }

        // Fallback to centralized genuine artist portrait resolution (Wikipedia / YTM artist portrait)
        // when Deezer has no accepted match or lacks an artist photograph.
        if (info?.pictureUrl.isNullOrBlank()) {
            val fallbackUrl = runCatching {
                com.gratia.music.data.network.ArtistImageFetcher.getArtistPictureUrl(artistName)
            }.getOrNull()
            if (!fallbackUrl.isNullOrBlank()) {
                info = info?.copy(pictureUrl = fallbackUrl) ?: ArtistInfo(
                    name = artistName,
                    pictureUrl = fallbackUrl,
                    fanCount = null,
                    isVerified = false,
                    biography = null,
                )
            }
        }

        // Biography is its own request with its own success: an artist page
        // shows the metric without a bio, or a bio without the metric.
        if (info != null && info.biography == null) {
            val bioName = if (info.name.isNotBlank() && info.name != artistName) info.name else artistName
            val biography = runCatching { WikipediaFetcher.getArtistBiography(bioName) }
                .getOrNull()
            info = info.copy(biography = biography)
        }

        if (info != null && info != cachedInfo) {
            try {
                val json = JSONObject().apply {
                    put("name", info.name)
                    put("pictureUrl", info.pictureUrl)
                    info.fanCount?.let { put("fanCount", it) }
                    put("isVerified", info.isVerified)
                    info.biography?.let { put("biography", it) }
                }
                cacheFile.writeText(json.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save cache: ${e.message}")
            }
        }
        return@withContext info
    }

    suspend fun getTrackContributors(
        title: String,
        artist: String,
        isrc: String? = null,
        durationMs: Long? = null,
    ): List<ContributorInfo> = withContext(Dispatchers.IO) {
        TrackCreditsRepository.getValidatedContributors(
            title = title,
            artist = artist,
            isrc = isrc,
            durationMs = durationMs,
        )
    }

    suspend fun updateLocalBiography(artistName: String, biography: String?) = withContext(Dispatchers.IO) {
        val context = GratiaApp.instance.applicationContext
        val cacheDir = File(context.filesDir, "artist_info_cache")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        
        val safeName = artistName.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cacheFile = File(cacheDir, "$safeName.json")
        
        val json = if (cacheFile.exists()) {
            try { JSONObject(cacheFile.readText()) } catch (e: Exception) { JSONObject() }
        } else JSONObject()
        
        json.put("name", artistName)
        if (biography == null) {
            json.put("biography", JSONObject.NULL)
        } else {
            json.put("biography", biography)
        }
        
        cacheFile.writeText(json.toString())
    }
}
