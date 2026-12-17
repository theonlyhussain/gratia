package com.gratia.music.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.gratia.music.GratiaApp
import com.gratia.music.artwork.ArtworkEntityType
import com.gratia.music.artwork.ArtworkQuality
import com.gratia.music.artwork.ArtworkRequestSpec
import com.gratia.music.artwork.ArtworkResolver
import com.gratia.music.artwork.ArtworkTrackMatcher
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.local.LocalAudioAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Pure cache-entry parser & TTL policy for artist image negative caching.
 *
 * Ensures legacy permanent `"NO_IMAGE"` values and expired misses are never kept
 * permanently, while transient errors or offline runs never write a negative entry.
 */
object ArtistImageCachePolicy {
    const val NEGATIVE_CACHE_TTL_MS: Long = 24L * 60 * 60 * 1000L
    private const val LEGACY_MISS_VALUE = "NO_IMAGE"
    private const val MISS_PREFIX = "MISS:"

    sealed interface CacheState {
        data class Hit(val url: String) : CacheState
        data object FreshMiss : CacheState
        data object ExpiredMiss : CacheState
        data object Empty : CacheState
    }

    fun evaluateCached(rawValue: String?, nowMs: Long): CacheState {
        if (rawValue.isNullOrBlank()) return CacheState.Empty
        if (rawValue == LEGACY_MISS_VALUE) return CacheState.ExpiredMiss
        if (rawValue.startsWith(MISS_PREFIX)) {
            val timestamp = rawValue.removePrefix(MISS_PREFIX).toLongOrNull() ?: return CacheState.ExpiredMiss
            return if (nowMs - timestamp in 0 until NEGATIVE_CACHE_TTL_MS) {
                CacheState.FreshMiss
            } else {
                CacheState.ExpiredMiss
            }
        }
        return CacheState.Hit(rawValue)
    }

    fun encodeMiss(nowMs: Long): String = "$MISS_PREFIX$nowMs"
}

object ArtistImageFetcher {
    private const val TAG = "ArtistImageFetcher"
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("artist_images", Context.MODE_PRIVATE)
    }

    suspend fun getArtistPictureUrl(artistName: String): String? = withContext(Dispatchers.IO) {
        val trimmed = artistName.trim()
        if (com.gratia.music.utils.ArtistParser.isUnknownArtistName(trimmed)) return@withContext null
        val cacheKey = trimmed.lowercase(java.util.Locale.ROOT)

        val nowMs = System.currentTimeMillis()
        val storedRaw = prefs?.getString(cacheKey, null) ?: prefs?.getString(artistName, null)
        when (val state = ArtistImageCachePolicy.evaluateCached(storedRaw, nowMs)) {
            is ArtistImageCachePolicy.CacheState.Hit -> {
                if (prefs?.getString(cacheKey, null) == null) {
                    prefs?.edit()?.putString(cacheKey, state.url)?.apply()
                }
                return@withContext state.url
            }
            ArtistImageCachePolicy.CacheState.FreshMiss -> return@withContext null
            ArtistImageCachePolicy.CacheState.ExpiredMiss -> {
                prefs?.edit()?.remove(cacheKey)?.remove(artistName)?.apply()
            }
            ArtistImageCachePolicy.CacheState.Empty -> Unit
        }

        val appCtx = runCatching { GratiaApp.instance.applicationContext }.getOrNull()
        val onlineEnabled = appCtx?.let {
            runCatching { SettingsDataStore(it).onlineDataEnabledFlow.first() }.getOrDefault(true)
        } ?: true
        if (!LocalAudioAvailability.isRemoteNetworkAllowed(NetworkMonitor.isOnline.value, onlineEnabled)) {
            return@withContext null
        }

        var hadTransientError = false

        // 1. Central ArtworkResolver (Deezer strict scored artist match + high-res transform)
        val fromResolver = try {
            val spec = ArtworkRequestSpec(
                entityType = ArtworkEntityType.ARTIST,
                artist = trimmed,
                title = trimmed,
                quality = ArtworkQuality.FULL,
                allowExternalEnrichment = true,
            )
            ArtworkResolver.default.resolve(spec)?.resolvedUrl
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            hadTransientError = true
            Log.w(TAG, "ArtworkResolver artist lookup failed for $trimmed: ${e.message}")
            null
        }
        if (!fromResolver.isNullOrBlank()) {
            prefs?.edit()?.putString(cacheKey, fromResolver)?.apply()
            return@withContext fromResolver
        }

        // 2. Wikipedia / Wikimedia Commons public artist portrait fallback
        val fromWiki = try {
            WikipediaFetcher.getArtistImageUrl(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            hadTransientError = true
            Log.w(TAG, "Wikipedia artist image failed for $trimmed: ${e.message}")
            null
        }
        if (!fromWiki.isNullOrBlank()) {
            prefs?.edit()?.putString(cacheKey, fromWiki)?.apply()
            return@withContext fromWiki
        }

        // 3. YouTube Music artist search + browse portrait fallback (matched strictly by artist name)
        val fromYtm = try {
            val ytmProvider = GratiaApp.instance.providerManager.youtubeMusicProvider
            val searchResp = ytmProvider.search(trimmed, filter = "artists", limit = 5)
            val matchedRef = searchResp.artists.firstOrNull { ref ->
                ArtworkTrackMatcher.matchArtist(trimmed, ref.name).accepted
            }
            val directThumb = matchedRef?.artworkUrl?.takeIf { it.isNotBlank() }
            if (directThumb != null) {
                directThumb
            } else if (!matchedRef?.id.isNullOrBlank()) {
                ytmProvider.getArtist(matchedRef!!.id!!)?.artworkUrl?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            hadTransientError = true
            Log.w(TAG, "YTM artist fallback failed for $trimmed: ${e.message}")
            null
        }
        if (!fromYtm.isNullOrBlank()) {
            prefs?.edit()?.putString(cacheKey, fromYtm)?.apply()
            return@withContext fromYtm
        }

        // Cache negative miss ONLY on authoritative empty lookup while online.
        if (!hadTransientError &&
            LocalAudioAvailability.isRemoteNetworkAllowed(NetworkMonitor.isOnline.value, onlineEnabled)
        ) {
            prefs?.edit()?.putString(cacheKey, ArtistImageCachePolicy.encodeMiss(System.currentTimeMillis()))?.apply()
        }
        return@withContext null
    }
}
