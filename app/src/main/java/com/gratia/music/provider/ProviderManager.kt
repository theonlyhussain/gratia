package com.gratia.music.provider

import android.content.Context
import android.util.Log
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class ProviderManager(
    private val context: Context
) {
    companion object {
        private const val TAG = "ProviderManager"

        /**
         * How long a Home page stays usable. Long enough that switching tabs
         * does not re-ask the endpoint, short enough that "New releases" is
         * not last week's list.
         */
        private const val HOME_CACHE_TTL_MS = 15 * 60 * 1000L

        /**
         * How long a category's cover is trusted. Long, because it is a mood
         * tile, not a release: the point of the TTL is that a re-worn category
         * eventually picks up fresh artwork, not that Explore chases it.
         */
        private const val ARTWORK_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val EXPLORE_TAXONOMY_TTL_MS = 12L * 60 * 60 * 1000L
        private const val CATEGORY_ARTWORK_RETRY_COOLDOWN_MS = 10L * 60 * 1000L
    }

    val youtubeMusicProvider = YouTubeMusicProvider()

    private val providers = mutableMapOf<MusicProviderType, MusicProvider>(
        MusicProviderType.YOUTUBE_MUSIC to youtubeMusicProvider
    )

    // In-memory short-term cache for resolved streaming URLs to avoid duplicate network calls
    // while the stream is active. Key: videoId, Value: CachedSource(source, resolvedAtMs)
    private data class CachedSource(val source: PlaybackSource, val resolvedAtMs: Long)
    private val streamCache = ConcurrentHashMap<String, CachedSource>()

    fun getProvider(type: MusicProviderType): MusicProvider? {
        return providers[type]
    }

    fun registerProvider(type: MusicProviderType, provider: MusicProvider) {
        providers[type] = provider
    }

    /**
     * Resolves playback source for a remote song.
     * Uses in-memory cache if the stream URL was resolved recently and hasn't expired.
     * If forceFresh is true, ignores cache and requests a brand new stream URL.
     *
     * @param reason why a fresh resolution is being forced — "403" for a stream
     *   refused mid-play, "manual" otherwise. A 403 also drops the resolver's own
     *   short-lived URL cache for the track: a refresh that replays the dead URL
     *   isn't a refresh.
     */
    suspend fun resolvePlayback(song: SongEntity, forceFresh: Boolean = false, reason: String = "manual"): PlaybackSource? {
        val providerType = MusicProviderType.fromId(song.storageProvider)
        if (providerType == MusicProviderType.LOCAL) {
            return null
        }

        val videoId = song.providerTrackId ?: song.id.removePrefix("ytm_")
        if (videoId.isBlank()) {
            Log.e(TAG, "Cannot resolve playback: missing providerTrackId for '${song.title}'")
            return null
        }

        val settings = com.gratia.music.data.SettingsDataStore(context)
        val isMetered = com.gratia.music.data.network.NetworkMonitor.isMetered()
        val qualityTier = com.gratia.music.player.StreamingQualityPolicy.resolveForNetwork(
            isMetered = isMetered,
            wifiSetting = settings.wifiQualityFlow.first(),
            mobileSetting = settings.mobileQualityFlow.first(),
        )
        val cacheKey = "$videoId@${qualityTier.maxKbps}"

        val now = System.currentTimeMillis()
        if (forceFresh) {
            Log.d(TAG, "STREAM_REFRESH reason=$reason videoId=$videoId tier=${qualityTier.key}")
            if (reason == "403") {
                com.gratia.music.provider.ytmusic.innertube.StreamResolver.forget(videoId)
            }
            streamCache.keys.removeAll { it == videoId || it.startsWith("$videoId@") }
        } else {
            val cached = streamCache[cacheKey]
            if (cached != null) {
                val expiresAt = cached.source.expiresAtMs
                val isExpired = if (expiresAt != null) {
                    now >= (expiresAt - 5 * 60 * 1000)
                } else {
                    (now - cached.resolvedAtMs) > (4 * 3600 * 1000)
                }

                if (!isExpired) {
                    Log.d(TAG, "Using cached streaming URL for $cacheKey")
                    return cached.source
                } else {
                    Log.d(TAG, "Cached streaming URL expired for $cacheKey, re-resolving...")
                    streamCache.remove(cacheKey)
                }
            }
        }

        val provider = getProvider(providerType) ?: run {
            Log.e(TAG, "No provider registered for $providerType")
            return null
        }

        Log.d(
            TAG,
            "STREAM_RESOLVE_POLICY videoId=$videoId metered=$isMetered tier=${qualityTier.key} maxKbps=${qualityTier.maxKbps}",
        )
        val freshSource = provider.resolvePlayback(videoId, maxKbps = qualityTier.maxKbps)
        if (freshSource != null) {
            streamCache[cacheKey] = CachedSource(freshSource, now)
        }
        return freshSource
    }

    fun invalidateStreamCache(videoId: String) {
        streamCache.keys.removeAll { it == videoId || it.startsWith("$videoId@") }
    }

    // ---- Home catalog cache --------------------------------------------------

    /**
     * Home's shelves come from an unofficial endpoint that is happy to answer
     * slowly and unhappy about being asked often, so the last good page is held
     * here and served while a refresh happens behind it. Home paints instantly
     * on the second visit instead of opening on a spinner every time.
     */
    private data class CachedHome(val sections: List<RemoteHomeSection>, val at: Long)

    @Volatile
    private var homeCache: CachedHome? = null

    private val homeLock = Mutex()

    /** The last good Home feed, if any — for painting before a refresh lands. */
    fun cachedHome(): List<RemoteHomeSection>? = homeCache?.sections

    private suspend fun isRemoteNetworkAllowed(): Boolean {
        val onlineDataEnabled = com.gratia.music.data.SettingsDataStore(context).onlineDataEnabledFlow.first()
        return com.gratia.music.data.local.LocalAudioAvailability.isRemoteNetworkAllowed(
            isOnline = com.gratia.music.data.network.NetworkMonitor.isOnline.value,
            onlineDataEnabled = onlineDataEnabled,
        )
    }

    /** Clears held Home cache (e.g. when entering strict offline mode). */
    fun clearHomeCache() {
        homeCache = null
    }

    /**
     * Home shelves: from memory when fresh enough, otherwise from the network.
     *
     * Respects both connectivity and the user's `onlineDataEnabled` setting:
     * when effectively offline, never makes requests and never serves stale remote shelves.
     */
    suspend fun getHomeCached(limit: Int = 8, forceRefresh: Boolean = false): List<RemoteHomeSection> {
        if (!isRemoteNetworkAllowed()) {
            Log.d(TAG, "HOME_OFFLINE_BLOCKED")
            return emptyList()
        }
        val cached = homeCache
        if (!forceRefresh && cached != null && isFresh(cached.at)) {
            Log.d(TAG, "HOME_CACHE_HIT shelves=${cached.sections.size}")
            return cached.sections
        }

        return homeLock.withLock {
            if (!isRemoteNetworkAllowed()) {
                return@withLock emptyList()
            }
            val current = homeCache
            if (!forceRefresh && current != null && isFresh(current.at)) {
                Log.d(TAG, "HOME_CACHE_HIT shelves=${current.sections.size}")
                return@withLock current.sections
            }

            Log.d(TAG, if (forceRefresh) "HOME_REFRESH" else "HOME_CACHE_MISS")
            val fresh = try {
                youtubeMusicProvider.getHome(limit)
            } catch (e: Exception) {
                Log.w(TAG, "getHome failed: ${e.message}")
                emptyList()
            }

            if (fresh.isNotEmpty()) {
                homeCache = CachedHome(fresh, System.currentTimeMillis())
                fresh
            } else {
                // Stale beats blank only while online: keep serving the last good page.
                current?.sections ?: emptyList()
            }
        }
    }

    private fun isFresh(resolvedAtMs: Long): Boolean =
        System.currentTimeMillis() - resolvedAtMs < HOME_CACHE_TTL_MS

    // ---- Explore categories cache -------------------------------------------

    private data class CachedCategories(val items: List<BrowseCategory>, val at: Long)

    @Volatile
    private var categoriesCache: CachedCategories? = null

    private val categoriesLock = Mutex()
    private val taxonomyDiskLoaded = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The last good Explore taxonomy, if any — for painting before a refresh lands. */
    fun cachedBrowseCategories(): List<BrowseCategory>? = categoriesCache?.items

    suspend fun primeBrowseCategoriesFromDisk(): List<BrowseCategory>? {
        categoriesCache?.items?.let { return it }
        if (!taxonomyDiskLoaded.compareAndSet(false, true)) return categoriesCache?.items
        val cachedDisk = runCatching {
            com.gratia.music.data.SettingsDataStore(context).exploreTaxonomyFlow.first()
        }.getOrNull()
        if (cachedDisk != null && cachedDisk.categories.isNotEmpty()) {
            categoriesCache = CachedCategories(cachedDisk.categories, cachedDisk.fetchedAtMs)
        }
        return categoriesCache?.items
    }

    /**
     * Explore categories: from memory or persisted disk taxonomy when fresh,
     * otherwise from the network. Never drops a working cached list if a refresh fails.
     */
    suspend fun getBrowseCategoriesCached(forceRefresh: Boolean = false): List<BrowseCategory> {
        if (!isRemoteNetworkAllowed()) {
            return emptyList()
        }
        if (categoriesCache == null) {
            primeBrowseCategoriesFromDisk()
        }
        val now = System.currentTimeMillis()
        val cached = categoriesCache
        if (!forceRefresh && cached != null && (now - cached.at < EXPLORE_TAXONOMY_TTL_MS)) {
            Log.d(TAG, "EXPLORE_CACHE_HIT categories=${cached.items.size}")
            return cached.items
        }

        return categoriesLock.withLock {
            val current = categoriesCache
            val lockNow = System.currentTimeMillis()
            if (!forceRefresh && current != null && (lockNow - current.at < EXPLORE_TAXONOMY_TTL_MS)) {
                Log.d(TAG, "EXPLORE_CACHE_HIT categories=${current.items.size}")
                return@withLock current.items
            }

            Log.d(TAG, if (forceRefresh) "EXPLORE_REFRESH" else "EXPLORE_CACHE_MISS")
            val fresh = try {
                youtubeMusicProvider.getBrowseCategories()
            } catch (e: Exception) {
                Log.w(TAG, "getBrowseCategories failed: ${e.message}")
                emptyList()
            }

            if (fresh.isNotEmpty()) {
                val updatedAt = System.currentTimeMillis()
                categoriesCache = CachedCategories(fresh, updatedAt)
                runCatching {
                    com.gratia.music.data.SettingsDataStore(context).saveExploreTaxonomy(fresh, updatedAt)
                }
                pruneCategoryArtwork(fresh.map { it.id }.toSet())
                fresh
            } else {
                current?.items ?: emptyList()
            }
        }
    }

    // ---- Explore category artwork -------------------------------------------

    /**
     * Representative artwork per category, resolved once and held for the
     * session. YouTube's mood/genre buttons carry no image of their own, so the
     * only honest source is the category's own page: the first playlist or album
     * it holds stands in for the category, and the tile is drawn from that rather
     * than from an invented gradient.
     *
     * Resolution is serialised on [artworkLock] on purpose. Explore can ask for a
     * dozen categories at once, and firing a dozen browse requests concurrently
     * is exactly the load the endpoint is unhappy about — one at a time, cached,
     * is both gentler and enough, since the tiles fade their covers in as they
     * arrive.
     */
    private val categoryArtwork = ConcurrentHashMap<String, String>()
    private val categoryArtworkFetchedAt = ConcurrentHashMap<String, Long>()
    private val categoryArtworkFailedUntil = ConcurrentHashMap<String, Long>()
    private val artworkLock = Mutex()
    private val artworkDiskLoaded = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * The artwork already known for each category, synchronously — the frame
     * Explore paints on its first composition can therefore draw real covers
     * without awaiting a single request.
     */
    fun cachedCategoryArtwork(): Map<String, String> = categoryArtwork.toMap()

    /**
     * Loads the on-disk category artwork index into memory. Once per process;
     * cheap to call from a screen's effect every time it is composed.
     */
    suspend fun primeCategoryArtwork() {
        if (!artworkDiskLoaded.compareAndSet(false, true)) return
        try {
            com.gratia.music.data.SettingsDataStore(context).categoryArtworkFlow.first()
                .forEach { (id, cached) ->
                    categoryArtwork.putIfAbsent(id, cached.url)
                    categoryArtworkFetchedAt.putIfAbsent(id, cached.fetchedAtMs)
                }
            Log.d(TAG, "CATEGORY_ARTWORK_CACHE_WARM entries=${categoryArtwork.size}")
        } catch (e: Exception) {
            Log.w(TAG, "primeCategoryArtwork failed: ${e.message}")
        }
    }

    private suspend fun pruneCategoryArtwork(liveIds: Set<String>) {
        val stale = categoryArtwork.keys.filterNot { it in liveIds }
        if (stale.isEmpty()) return
        stale.forEach {
            categoryArtwork.remove(it)
            categoryArtworkFetchedAt.remove(it)
        }
        runCatching {
            val settings = com.gratia.music.data.SettingsDataStore(context)
            settings.putCategoryArtwork(emptyMap(), liveCategoryIds = liveIds)
        }
    }

    /**
     * A representative cover for one category.
     *
     * Resolution order is the whole point: the category's own thumbnail, then
     * whatever was already resolved in this process or a previous one, then a
     * lookup — and only the lookup costs anything. The lookup is serialised on
     * [artworkLock] on purpose, because Explore asks for a dozen categories at
     * once and a dozen concurrent browse requests is exactly the load this
     * endpoint is unhappy about.
     */
    suspend fun getCategoryArtwork(category: BrowseCategory, forceRefresh: Boolean = false): String? {
        if (!isRemoteNetworkAllowed()) {
            return null
        }
        category.thumbnailUrl?.takeIf { it.isNotBlank() }?.let {
            Log.d(TAG, "CATEGORY_ARTWORK_CACHE_HIT source=category id=${category.id}")
            return it
        }

        awaitArtworkWarm()

        val known = categoryArtwork[category.id]
        val knownAt = categoryArtworkFetchedAt[category.id] ?: 0L
        if (!forceRefresh && !known.isNullOrBlank() &&
            System.currentTimeMillis() - knownAt < ARTWORK_TTL_MS
        ) {
            Log.d(TAG, "CATEGORY_ARTWORK_CACHE_HIT source=store id=${category.id}")
            return known
        }

        val failedCooldown = categoryArtworkFailedUntil[category.id] ?: 0L
        if (!forceRefresh && System.currentTimeMillis() < failedCooldown) {
            return null
        }

        return artworkLock.withLock {
            val recheck = categoryArtwork[category.id]
            val recheckAt = categoryArtworkFetchedAt[category.id] ?: 0L
            if (!forceRefresh && !recheck.isNullOrBlank() &&
                System.currentTimeMillis() - recheckAt < ARTWORK_TTL_MS
            ) {
                Log.d(TAG, "CATEGORY_ARTWORK_CACHE_HIT source=store id=${category.id}")
                return@withLock recheck
            }

            val recheckCooldown = categoryArtworkFailedUntil[category.id] ?: 0L
            if (!forceRefresh && System.currentTimeMillis() < recheckCooldown) {
                return@withLock null
            }

            Log.d(TAG, "CATEGORY_ARTWORK_LOAD id=${category.id}")
            val art = try {
                youtubeMusicProvider.getBrowsePage(category).sections
                    .asSequence()
                    .flatMap { it.entries.asSequence() }
                    .mapNotNull { entry ->
                        when (entry) {
                            is BrowseEntry.Album -> entry.album.artworkUrl
                            is BrowseEntry.Playlist -> entry.playlist.artworkUrl
                            is BrowseEntry.Artist -> entry.artist.artworkUrl
                            is BrowseEntry.Track -> entry.track.artworkUrl
                        }
                    }
                    .firstOrNull { !it.isNullOrBlank() }
            } catch (e: Exception) {
                Log.w(TAG, "CATEGORY_ARTWORK_FAIL id=${category.id} ${e.message}")
                null
            }

            if (art != null) {
                val normalizedArt = com.gratia.music.artwork.ArtworkUrlTransformer.transformForBucket(
                    art,
                    com.gratia.music.artwork.ArtworkQuality.MEDIUM.maxPx,
                ) ?: art
                val now = System.currentTimeMillis()
                categoryArtworkFailedUntil.remove(category.id)
                categoryArtwork[category.id] = normalizedArt
                categoryArtworkFetchedAt[category.id] = now
                runCatching {
                    com.gratia.music.data.SettingsDataStore(context).putCategoryArtwork(
                        mapOf(
                            category.id to com.gratia.music.data.SettingsDataStore.CachedCategoryArtwork(
                                url = normalizedArt,
                                fetchedAtMs = now,
                            )
                        )
                    )
                }
                normalizedArt
            } else {
                // Back off temporary/empty category lookups for 10 min so revisiting Explore
                // does not hammer failing categories on every navigation.
                categoryArtworkFetchedAt[category.id] = 0L
                categoryArtworkFailedUntil[category.id] = System.currentTimeMillis() + CATEGORY_ARTWORK_RETRY_COOLDOWN_MS
                null
            }
        }
    }

    /** Waits for the on-disk index if a caller raced ahead of the priming call. */
    private suspend fun awaitArtworkWarm() {
        if (artworkDiskLoaded.get() && categoryArtwork.isEmpty()) {
            // Primed and genuinely empty: nothing to wait for.
            return
        }
        if (!artworkDiskLoaded.get()) {
            primeCategoryArtwork()
        }
    }

    suspend fun resolveForDownload(song: SongEntity, maxKbps: Int): PlaybackSource? {
        val providerType = MusicProviderType.fromId(song.storageProvider)
        if (providerType == MusicProviderType.LOCAL) {
            return null
        }
        val videoId = song.providerTrackId ?: song.id.removePrefix("ytm_")
        if (videoId.isBlank()) return null
        
        return if (providerType == MusicProviderType.YOUTUBE_MUSIC) {
            try {
                val stream = com.gratia.music.provider.ytmusic.innertube.StreamResolver.resolveForDownload(videoId, maxKbps)
                // Carry the *resolved* format through: the download's codec,
                // container and bitrate are facts about the bytes that were
                // kept, and they are what lets the player say "Downloaded ·
                // AAC · 256 kbps" truthfully instead of only naming the
                // source. Dropping them here was why every download reported
                // no format at all.
                PlaybackSource(
                    videoId = videoId,
                    streamUrl = stream.url,
                    mimeType = stream.downloadMimeType,
                    format = stream.downloadExtension,
                    bitrate = stream.kbps,
                )
            } catch (e: Exception) {
                Log.e(TAG, "resolveForDownload failed", e)
                null
            }
        } else {
            // Other providers might not support specific quality downloads yet, fallback to standard resolve
            getProvider(providerType)?.resolvePlayback(videoId)
        }
    }

    fun clearCache() {
        streamCache.clear()
    }
}
