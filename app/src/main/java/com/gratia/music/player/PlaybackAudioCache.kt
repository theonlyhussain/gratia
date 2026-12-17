package com.gratia.music.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.CachedAudioEntity
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Process-wide owner of Gratia's single Media3 playback audio cache (`cacheDir/audio_cache`)
 * and its Room metadata index (`cached_audio`).
 *
 * Guarantees:
 * - Only ONE [SimpleCache] instance ever opens `cacheDir/audio_cache`.
 * - Downloaded tracks and local library files bypass this cache completely.
 * - Partial stream buffers are never promoted as complete cached songs.
 * - Entries are retained >= 15 days without replay, pruned under storage pressure in LRU order,
 *   and never evicted while active on the player.
 */
@UnstableApi
class PlaybackAudioCache private constructor(private val appContext: Context) {

    private val cacheLock = Any()
    private val maintenanceMutex = Mutex()

    @Volatile
    private var simpleCacheInstance: SimpleCache? = null

    @Volatile
    var activeCacheKey: String? = null
        private set

    val cacheDir: File
        get() = File(appContext.cacheDir, AUDIO_CACHE_DIR)

    val simpleCache: SimpleCache
        get() = simpleCacheInstance ?: synchronized(cacheLock) {
            simpleCacheInstance ?: run {
                cacheDir.mkdirs()
                val evictor = LeastRecentlyUsedCacheEvictor(PlaybackCachePolicy.DEFAULT_MAX_CACHE_BYTES)
                val dbProvider = StandaloneDatabaseProvider(appContext)
                SimpleCache(cacheDir, evictor, dbProvider).also {
                    simpleCacheInstance = it
                }
            }
        }

    fun cacheDataSourceFactory(upstreamFactory: androidx.media3.datasource.DataSource.Factory): CacheDataSource.Factory {
        val cache = simpleCache
        val sinkFactory = CacheDataSink.Factory()
            .setCache(cache)
            .setFragmentSize(2L * 1024 * 1024)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(sinkFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun setActiveSong(songId: String?) {
        val nextKey = songId?.takeIf { it.isNotBlank() }?.let(::cacheKeyForSongId)
        activeCacheKey = nextKey
    }

    /**
     * Checks against actual [SimpleCache] spans whether [songId] has 100% of its audio
     * bytes cached cleanly on disk. Never returns true for partial streams or empty metadata.
     */
    fun isSongCompletelyCached(songId: String): Boolean {
        if (songId.isBlank()) return false
        return runCatching {
            val key = cacheKeyForSongId(songId)
            val cache = simpleCache
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (contentLength <= 0L || contentLength == C.LENGTH_UNSET.toLong()) return@runCatching false
            cache.isCached(key, 0L, contentLength)
        }.getOrDefault(false)
    }

    fun inspectKeyStats(songId: String): Pair<Long, Long> = runCatching {
        val key = cacheKeyForSongId(songId)
        val cache = simpleCache
        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        val cachedBytes = cache.getCachedBytes(key, 0L, Long.MAX_VALUE)
        cachedBytes to contentLength
    }.getOrDefault(0L to C.LENGTH_UNSET.toLong())

    /**
     * Records or updates [CachedAudioEntity] for [song] based on the actual spans currently in
     * [SimpleCache]. Only complete streams (`isComplete == true`) appear in the Cached UI.
     */
    suspend fun syncEntryFromCache(song: SongEntity, markAccessed: Boolean = true) = withContext(Dispatchers.IO) {
        if (song.storageProvider == "local" || song.isDownloaded) return@withContext
        val key = cacheKeyForSongId(song.id)
        val cache = runCatching { simpleCache }.getOrNull() ?: return@withContext
        val dao = GratiaDatabase.getInstance(appContext).cachedAudioDao()

        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        val cachedBytes = cache.getCachedBytes(key, 0L, Long.MAX_VALUE)
        val complete = contentLength > 0L && cache.isCached(key, 0L, contentLength)

        if (cachedBytes <= 0L) {
            dao.deleteBySongId(song.id)
            return@withContext
        }

        val now = System.currentTimeMillis()
        val existing = dao.getBySongId(song.id)
        dao.upsert(
            CachedAudioEntity(
                songId = song.id,
                cacheKey = key,
                title = song.title,
                artist = song.artist,
                album = song.album,
                artworkUrl = song.artworkUrl ?: existing?.artworkUrl,
                coverArtPath = song.coverArtPath ?: existing?.coverArtPath,
                providerTrackId = song.providerTrackId ?: existing?.providerTrackId,
                storageProvider = song.storageProvider,
                durationMs = if (song.durationMs > 0L) song.durationMs else (existing?.durationMs ?: 0L),
                cachedBytes = cachedBytes,
                contentLength = contentLength,
                isComplete = complete,
                cachedAt = existing?.cachedAt ?: now,
                lastAccessedAt = if (markAccessed) now else (existing?.lastAccessedAt ?: now),
            )
        )

        if (complete) {
            runMaintenance()
        }
    }

    /** Refreshes [lastAccessedAt] when a cached song is replayed. */
    suspend fun touchLastAccessed(songId: String) = withContext(Dispatchers.IO) {
        val dao = GratiaDatabase.getInstance(appContext).cachedAudioDao()
        dao.updateLastAccessed(songId, System.currentTimeMillis())
    }

    /**
     * Observes complete, verified playback-cached entries ordered by most recently accessed.
     * Reconciles Room against actual [SimpleCache] spans so externally evicted/missing audio
     * never shows up as cached.
     */
    fun observeVerifiedCachedSongs(): Flow<List<CachedAudioEntity>> {
        val dao = GratiaDatabase.getInstance(appContext).cachedAudioDao()
        return dao.observeCompleteCachedAudio().map { rows ->
            withContext(Dispatchers.IO) {
                reconcileRowsWithCache(rows, dao)
            }
        }
    }

    suspend fun getVerifiedCachedSongsOnce(): List<CachedAudioEntity> = withContext(Dispatchers.IO) {
        val dao = GratiaDatabase.getInstance(appContext).cachedAudioDao()
        reconcileRowsWithCache(dao.getAllOnce().filter { it.isComplete }, dao)
    }

    private suspend fun reconcileRowsWithCache(
        rows: List<CachedAudioEntity>,
        dao: com.gratia.music.data.dao.CachedAudioDao,
    ): List<CachedAudioEntity> {
        if (rows.isEmpty()) return emptyList()
        val cache = runCatching { simpleCache }.getOrNull() ?: return emptyList()
        val valid = mutableListOf<CachedAudioEntity>()
        val staleIds = mutableListOf<String>()

        for (row in rows) {
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(row.cacheKey))
            val cachedBytes = cache.getCachedBytes(row.cacheKey, 0L, Long.MAX_VALUE)
            val completeOnDisk = contentLength > 0L && cachedBytes >= contentLength && cache.isCached(row.cacheKey, 0L, contentLength)
            if (completeOnDisk) {
                if (cachedBytes != row.cachedBytes || contentLength != row.contentLength) {
                    val updated = row.copy(cachedBytes = cachedBytes, contentLength = contentLength)
                    dao.upsert(updated)
                    valid.add(updated)
                } else {
                    valid.add(row)
                }
            } else {
                staleIds.add(row.songId)
            }
        }

        if (staleIds.isNotEmpty()) {
            dao.deleteBySongIds(staleIds)
        }
        return valid
    }

    /**
     * Enforces >= 15-day retention + LRU size limit without interrupting [activeCacheKey].
     */
    suspend fun runMaintenance(): Unit = withContext(Dispatchers.IO) {
        maintenanceMutex.withLock {
            val cache = runCatching { simpleCache }.getOrNull() ?: return@withLock
            val dao = GratiaDatabase.getInstance(appContext).cachedAudioDao()
            val maxMb = runCatching { SettingsDataStore(appContext).cacheLimitMbFlow.first() }.getOrDefault(500)
            val maxBytes = (maxMb.toLong() * 1024L * 1024L).coerceAtLeast(100L * 1024L * 1024L)
            val now = System.currentTimeMillis()

            val rows = dao.getAllOnce()
            val evictions = PlaybackCachePolicy.selectEvictions(
                entries = rows,
                maxTotalBytes = maxBytes,
                nowMs = now,
                activeCacheKey = activeCacheKey,
            )
            if (evictions.isNotEmpty()) {
                Log.d(TAG, "Evicting ${evictions.size} playback cache entries")
                evictions.forEach { entry ->
                    runCatching { cache.removeResource(entry.cacheKey) }
                }
                dao.deleteBySongIds(evictions.map { it.songId })
            }
        }
    }

    /**
     * Clears temporary playback cache while keeping [activeCacheKey] safe if playback is running.
     * Never deletes downloaded songs, local music, playlists, favorites, lyrics, or listening history.
     */
    suspend fun clearPlaybackCache(): Int = withContext(Dispatchers.IO) {
        maintenanceMutex.withLock {
            val cache = runCatching { simpleCache }.getOrNull() ?: return@withLock 0
            val dao = GratiaDatabase.getInstance(appContext).cachedAudioDao()
            val active = activeCacheKey
            val keys = cache.keys.toList()
            var removed = 0
            keys.forEach { key ->
                if (active == null || key != active) {
                    runCatching { cache.removeResource(key) }
                    removed++
                }
            }
            if (active == null) {
                dao.clearAll()
            } else {
                val nonActiveIds = dao.getAllOnce().filter { it.cacheKey != active }.map { it.songId }
                if (nonActiveIds.isNotEmpty()) {
                    dao.deleteBySongIds(nonActiveIds)
                }
            }
            removed
        }
    }

    companion object {
        private const val TAG = "PlaybackAudioCache"
        private const val AUDIO_CACHE_DIR = "audio_cache"
        private const val CACHED_TRACK_HOST = "cache.gratia.local"

        @Volatile
        private var instance: PlaybackAudioCache? = null

        fun getInstance(context: Context): PlaybackAudioCache {
            return instance ?: synchronized(this) {
                instance ?: PlaybackAudioCache(context.applicationContext).also { instance = it }
            }
        }

        fun cacheKeyForSongId(songId: String): String = "audio_$songId"

        fun cachedPlaceholderUri(songId: String): String =
            "https://$CACHED_TRACK_HOST/track/$songId"

        fun isCachedPlaceholderUri(uri: String?): Boolean =
            uri?.contains(CACHED_TRACK_HOST) == true
    }
}
