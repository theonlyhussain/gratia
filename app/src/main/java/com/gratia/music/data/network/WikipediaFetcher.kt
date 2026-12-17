package com.gratia.music.data.network

import android.util.Log
import com.gratia.music.GratiaApp
import com.gratia.music.artwork.ArtworkTrackMatcher
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.local.LocalAudioAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object WikipediaFetcher {
    private const val TAG = "WikipediaFetcher"
    private const val NEGATIVE_TTL_MS = 24L * 60 * 60 * 1000
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: android.content.Context) {
        prefs = context.getSharedPreferences("wiki_bios", android.content.Context.MODE_PRIVATE)
    }

    suspend fun getArtistBiography(artistName: String): String? = withContext(Dispatchers.IO) {
        if (com.gratia.music.utils.ArtistParser.isUnknownArtistName(artistName)) return@withContext null

        val cached = prefs?.getString(artistName, null)
        if (cached != null) {
            if (cached == "NO_BIO") {
                prefs?.edit()?.remove(artistName)?.apply()
            } else if (cached.startsWith("MISS:")) {
                val ts = cached.removePrefix("MISS:").toLongOrNull() ?: 0L
                if (System.currentTimeMillis() - ts < NEGATIVE_TTL_MS) return@withContext null
            } else {
                return@withContext cached
            }
        }

        val appCtx = runCatching { GratiaApp.instance.applicationContext }.getOrNull()
        val onlineEnabled = appCtx?.let {
            runCatching { SettingsDataStore(it).onlineDataEnabledFlow.first() }.getOrDefault(true)
        } ?: true
        if (LocalAudioAvailability.isEffectiveOffline(NetworkMonitor.isOnline.value, onlineEnabled)) {
            return@withContext null
        }

        var hadNetworkFailure = false
        suspend fun tryQuery(q: String): String? {
            return when (val r = fetchSummary(q)) {
                is FetchResult.Success -> r.value
                FetchResult.Missing -> null
                FetchResult.Error -> {
                    hadNetworkFailure = true
                    null
                }
            }
        }

        var bio = tryQuery(artistName)
        if (bio == null || isDisambiguation(bio)) {
            bio = tryQuery("$artistName (musician)")
        }
        if (bio == null || isDisambiguation(bio)) {
            bio = tryQuery("$artistName (band)")
        }

        if (bio != null && !isDisambiguation(bio)) {
            prefs?.edit()?.putString(artistName, bio)?.apply()
            return@withContext bio
        }
        if (!hadNetworkFailure && LocalAudioAvailability.isRemoteNetworkAllowed(NetworkMonitor.isOnline.value, onlineEnabled)) {
            prefs?.edit()?.putString(artistName, "MISS:${System.currentTimeMillis()}")?.apply()
        }
        return@withContext null
    }

    /**
     * Public Wikimedia Commons / Wikipedia artist portrait fallback (no API keys).
     */
    suspend fun getArtistImageUrl(artistName: String): String? = withContext(Dispatchers.IO) {
        val trimmed = artistName.trim()
        if (com.gratia.music.utils.ArtistParser.isUnknownArtistName(trimmed)) return@withContext null

        val titleCased = trimmed.split(Regex("\\s+")).joinToString(" ") { word ->
            word.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(java.util.Locale.ROOT) else ch.toString()
            }
        }
        val queries = linkedSetOf(
            trimmed,
            titleCased,
            "$trimmed (musician)",
            "$trimmed (band)",
            "$titleCased (musician)",
            "$titleCased (band)",
        )
        for (q in queries) {
            val url = fetchPageImage(q)
            if (url != null) return@withContext url
        }
        searchPageImage(trimmed)
    }

    private fun isDisambiguation(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("may refer to:") || lower.contains("disambiguation")
    }

    private sealed interface FetchResult {
        data class Success(val value: String) : FetchResult
        data object Missing : FetchResult
        data object Error : FetchResult
    }

    private fun fetchSummary(query: String): FetchResult {
        return try {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val urlString =
                "https://en.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=true&explaintext=true&titles=$encodedQuery&format=json&redirects=1"
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Gratia Music Player (https://github.com/theonlyhussain/gratia)")
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                val pages = JSONObject(responseText).optJSONObject("query")?.optJSONObject("pages")
                    ?: return FetchResult.Missing
                val firstKey = pages.keys().next()
                if (firstKey == "-1") return FetchResult.Missing
                val extract = pages.getJSONObject(firstKey).optString("extract", "").trim()
                if (extract.isNotEmpty()) FetchResult.Success(extract) else FetchResult.Missing
            } else {
                FetchResult.Error
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch biography from Wikipedia: ${e.message}")
            FetchResult.Error
        }
    }

    private fun fetchPageImage(query: String): String? {
        return try {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val urlString =
                "https://en.wikipedia.org/w/api.php?action=query&prop=pageimages&piprop=original|thumbnail&pithumbsize=800&titles=$encodedQuery&format=json&redirects=1"
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Gratia Music Player (https://github.com/theonlyhussain/gratia)")
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                val pages = JSONObject(responseText).optJSONObject("query")?.optJSONObject("pages") ?: return null
                val firstKey = pages.keys().next()
                if (firstKey == "-1") return null
                val page = pages.getJSONObject(firstKey)
                val imgUrl = page.optJSONObject("original")?.optString("source")?.takeIf { it.isNotBlank() }
                    ?: page.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.isNotBlank() }
                imgUrl?.takeIf { isUsableWikiImageUrl(it) }
            } else {
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wikipedia image lookup failed for $query: ${e.message}")
            null
        }
    }

    private fun searchPageImage(artistName: String): String? {
        return try {
            val encodedQuery = URLEncoder.encode("$artistName musician", "UTF-8")
            val urlString =
                "https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$encodedQuery&gsrlimit=4&prop=pageimages&piprop=original|thumbnail&pithumbsize=800&format=json"
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Gratia Music Player (https://github.com/theonlyhussain/gratia)")
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val responseText = connection.inputStream.bufferedReader().use { it.readText() }
            val pages = JSONObject(responseText).optJSONObject("query")?.optJSONObject("pages") ?: return null
            val sortedPages = buildList {
                val keys = pages.keys()
                while (keys.hasNext()) {
                    add(pages.getJSONObject(keys.next()))
                }
            }.sortedBy { it.optInt("index", Int.MAX_VALUE) }

            for (page in sortedPages) {
                val pageTitle = page.optString("title", "")
                val cleanTitle = pageTitle.replace(Regex("\\s*\\([^)]*\\)$"), "").trim()
                if (!ArtworkTrackMatcher.matchArtist(artistName, cleanTitle).accepted) continue
                val imgUrl = page.optJSONObject("original")?.optString("source")?.takeIf { it.isNotBlank() }
                    ?: page.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.isNotBlank() }
                    ?: continue
                if (isUsableWikiImageUrl(imgUrl)) return imgUrl
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Wikipedia search image lookup failed for $artistName: ${e.message}")
            null
        }
    }

    private fun isUsableWikiImageUrl(url: String): Boolean {
        val lower = url.lowercase(java.util.Locale.ROOT)
        return !lower.endsWith(".svg") &&
            !lower.contains("disambig") &&
            !lower.contains("flag_of_") &&
            !lower.contains("commons-logo") &&
            !lower.contains("wikidata-logo")
    }
}
