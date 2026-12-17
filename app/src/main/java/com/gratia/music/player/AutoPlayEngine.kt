package com.gratia.music.player

import android.util.Log
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.provider.RemoteTrack
import com.gratia.music.provider.RemoteTrackMapper
import com.gratia.music.provider.sources.TrackMatcher
import com.gratia.music.utils.ArtistParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * What one radio request came back with.
 *
 * [Tracks] with an empty list is a genuine answer — the catalogue had nothing
 * to add (or a local track had no confident online recording match).
 * [Failed] means the device is offline, online data is disabled, or the network/
 * endpoint failed.
 */
sealed interface RadioOutcome {
    data class Tracks(val suggestions: List<SongEntity>) : RadioOutcome
    data object Failed : RadioOutcome
}

/**
 * Online AutoPlay / Radio suggestion engine.
 *
 * Generates continuation queues from YouTube Music's watch/radio queue for both:
 * 1. Remote / downloaded tracks that already carry a `videoId`, and
 * 2. Local on-device tracks, by matching their title, artist, album, and duration
 *    against YouTube Music via [TrackMatcher] and seeding the radio from the matched
 *    online track (never falling back to random local songs).
 */
class AutoPlayEngine(
    @Suppress("unused") private val repository: SongRepository? = null,
    private val searchOnlineTracks: suspend (query: String, limit: Int) -> List<RemoteTrack> = { query, limit ->
        GratiaApp.instance.providerManager.youtubeMusicProvider
            .search(query, filter = "songs", limit = limit)
            .tracks
    },
    private val fetchRelatedTracks: suspend (videoId: String) -> List<RemoteTrack> = { videoId ->
        GratiaApp.instance.providerManager.youtubeMusicProvider.getRelatedTracks(videoId)
    },
    private val isEffectiveOfflineProvider: suspend () -> Boolean = {
        val online = com.gratia.music.data.network.NetworkMonitor.isOnline.value
        val onlineDataEnabled = (GratiaApp.instance.applicationContext as? GratiaApp)
            ?.onlineDataEnabledState?.value
            ?: runCatching {
                com.gratia.music.data.SettingsDataStore(GratiaApp.instance.applicationContext).onlineDataEnabledFlow.first()
            }.getOrDefault(true)
        com.gratia.music.data.local.LocalAudioAvailability.isEffectiveOffline(online, onlineDataEnabled)
    },
) {

    companion object {
        private const val TAG = "AutoPlayEngine"
        private const val SEED_SEARCH_LIMIT = 15
        private const val MAX_SEED_CACHE_SIZE = 200
        private const val NO_ARTIST_DURATION_TOLERANCE_SEC = 12
    }

    private fun logDebug(msg: String) {
        runCatching { Log.d(TAG, msg) }
    }

    private fun logWarn(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    private sealed interface SeedResolution {
        data class Matched(val videoId: String) : SeedResolution
        data object NoMatch : SeedResolution
        data object Failed : SeedResolution
    }

    private val localSeedCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_SEED_CACHE_SIZE
    }

    /**
     * Fetches online AutoPlay suggestions for any [seedSong] (remote, downloaded, or local).
     */
    suspend fun suggestionsForTrack(
        seedSong: SongEntity,
        knownIds: Set<String>,
        knownSongs: List<SongEntity> = emptyList(),
    ): RadioOutcome = withContext(Dispatchers.IO) {
        if (isEffectiveOfflineProvider()) {
            logDebug("AUTOPLAY_OFFLINE_SKIP song=${seedSong.id}")
            return@withContext RadioOutcome.Failed
        }

        val directVideoId = RadioQueue.seedVideoIdOf(seedSong)
        if (directVideoId != null) {
            return@withContext radioSuggestionsInternal(
                seedVideoId = directVideoId,
                knownIds = knownIds,
                seedSong = seedSong,
                knownSongs = knownSongs,
            )
        }

        val seedVideoId = when (val resolved = resolveOnlineSeedForLocalTrack(seedSong)) {
            is SeedResolution.Matched -> resolved.videoId
            SeedResolution.NoMatch -> {
                logDebug("AUTOPLAY_LOCAL_SEED_UNMATCHED title='${seedSong.title}' artist='${seedSong.artist}'")
                return@withContext RadioOutcome.Tracks(emptyList())
            }
            SeedResolution.Failed -> return@withContext RadioOutcome.Failed
        }

        radioSuggestionsInternal(
            seedVideoId = seedVideoId,
            knownIds = knownIds + seedVideoId + "ytm_$seedVideoId",
            seedSong = seedSong,
            knownSongs = knownSongs,
        )
    }

    /**
     * The radio continuation for [seedVideoId], mapped into Gratia's unified
     * track model and filtered down to usable suggestions.
     */
    suspend fun radioSuggestions(
        seedVideoId: String,
        knownIds: Set<String>,
        seedSong: SongEntity? = null,
        knownSongs: List<SongEntity> = emptyList(),
    ): RadioOutcome = withContext(Dispatchers.IO) {
        if (isEffectiveOfflineProvider()) {
            logDebug("AUTOPLAY_OFFLINE_SKIP seed=$seedVideoId")
            return@withContext RadioOutcome.Failed
        }
        radioSuggestionsInternal(
            seedVideoId = seedVideoId,
            knownIds = knownIds,
            seedSong = seedSong,
            knownSongs = knownSongs,
        )
    }

    private suspend fun radioSuggestionsInternal(
        seedVideoId: String,
        knownIds: Set<String>,
        seedSong: SongEntity?,
        knownSongs: List<SongEntity>,
    ): RadioOutcome {
        logDebug("AUTOPLAY_REQUEST seed=$seedVideoId")

        val mapped = try {
            fetchRelatedTracks(seedVideoId).map { RemoteTrackMapper.toSongEntity(it) }
        } catch (e: Exception) {
            logWarn("AUTOPLAY_ERROR seed=$seedVideoId stage=radio ${e.message}")
            return RadioOutcome.Failed
        }

        logDebug("AUTOPLAY_RESULT_COUNT seed=$seedVideoId count=${mapped.size}")

        val filtered = RadioQueue.filterSuggestions(
            seedVideoId = seedVideoId,
            candidates = mapped,
            alreadyKnown = knownIds,
            seedSong = seedSong,
            knownSongs = knownSongs,
        )

        val duplicates = mapped.size - filtered.size
        logDebug("AUTOPLAY_FILTERED_COUNT seed=$seedVideoId dropped=$duplicates kept=${filtered.size}")

        return RadioOutcome.Tracks(filtered)
    }

    private suspend fun resolveOnlineSeedForLocalTrack(song: SongEntity): SeedResolution {
        val cacheKey = seedCacheKey(song)
        synchronized(localSeedCache) {
            localSeedCache[cacheKey]?.let { cached ->
                return if (cached.isNotBlank()) SeedResolution.Matched(cached) else SeedResolution.NoMatch
            }
        }

        val cleanTitle = song.title.trim()
        if (cleanTitle.isBlank()) return SeedResolution.NoMatch

        val cleanArtist = ArtistParser.getPrimaryArtist(song)
            .takeUnless { ArtistParser.isUnknownArtistName(it) }
            .orEmpty()
        val cleanAlbum = song.album
            ?.trim()
            ?.takeUnless { ArtistParser.isUnknownArtistName(it) }
        val durationSec = (song.durationMs / 1000L).toInt().takeIf { it > 0 }

        val target = TrackMatcher.Target(
            title = cleanTitle,
            artist = cleanArtist,
            durationSec = durationSec,
            album = cleanAlbum,
            isExplicit = song.explicit.takeIf { it },
        )
        val queries = TrackMatcher.queries(target)
        if (queries.isEmpty()) return SeedResolution.NoMatch

        var hadSuccess = false
        var lastError: Exception? = null
        val candidatePool = LinkedHashMap<String, RemoteTrack>()

        for (q in queries) {
            try {
                val results = searchOnlineTracks(q, SEED_SEARCH_LIMIT)
                hadSuccess = true
                for (track in results) {
                    val vid = track.videoId.ifBlank { track.id.removePrefix("ytm_") }.trim()
                    if (vid.isNotBlank()) {
                        candidatePool.putIfAbsent(vid, track)
                    }
                }
                val bestSoFar = pickBestMatchedTrack(candidatePool.values.toList(), target, hasKnownArtist = cleanArtist.isNotBlank())
                if (bestSoFar != null && cleanArtist.isNotBlank()) {
                    break
                }
            } catch (e: Exception) {
                logWarn("AUTOPLAY_SEED_SEARCH_ERROR query='$q' ${e.message}")
                lastError = e
            }
        }

        if (!hadSuccess && lastError != null) {
            return SeedResolution.Failed
        }

        val winner = pickBestMatchedTrack(
            candidates = candidatePool.values.toList(),
            target = target,
            hasKnownArtist = cleanArtist.isNotBlank(),
        )
        val winnerVideoId = winner?.let { it.videoId.ifBlank { it.id.removePrefix("ytm_") }.trim() }
            ?.takeIf { it.isNotBlank() }

        if (winnerVideoId != null) {
            synchronized(localSeedCache) {
                localSeedCache[cacheKey] = winnerVideoId
            }
            logDebug(
                "AUTOPLAY_LOCAL_SEED_MATCHED localId=${song.id} title='${song.title}' -> videoId=$winnerVideoId (${winner.title} - ${winner.artistDisplay})",
            )
            return SeedResolution.Matched(winnerVideoId)
        }

        if (hadSuccess && lastError == null) {
            synchronized(localSeedCache) {
                localSeedCache[cacheKey] = ""
            }
        }
        return SeedResolution.NoMatch
    }

    private fun pickBestMatchedTrack(
        candidates: List<RemoteTrack>,
        target: TrackMatcher.Target,
        hasKnownArtist: Boolean,
    ): RemoteTrack? {
        if (candidates.isEmpty()) return null
        val ranked = TrackMatcher.ranked(candidates, target)
        return ranked.firstOrNull { candidate ->
            if (!hasKnownArtist && target.durationSec != null) {
                // Without an artist name to verify the recording, require tight duration
                // agreement so ambiguous titles don't hijack AutoPlay radio.
                TrackMatcher.withinSeconds(candidate, target, NO_ARTIST_DURATION_TOLERANCE_SEC)
            } else {
                true
            }
        }
    }

    private fun seedCacheKey(song: SongEntity): String =
        "${song.id}|${song.title.trim()}|${song.artist.trim()}|${song.durationMs}"
}
