package com.gratia.music

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.gratia.music.audio.EqualizerManager
import com.gratia.music.audio.EqualizerRepository
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.player.PlayerManager
import com.gratia.music.ui.components.ArtworkSizeMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class GratiaApp : Application(), ImageLoaderFactory {

    lateinit var database: GratiaDatabase
        private set

    lateinit var playerManager: PlayerManager
        private set

    lateinit var lyricsManager: com.gratia.music.lyrics.LyricsManager
        private set

    lateinit var equalizerManager: EqualizerManager
        private set

    lateinit var sleepTimerManager: com.gratia.music.player.SleepTimerManager
        private set

    lateinit var preloadManager: com.gratia.music.player.PreloadManager
        private set

    lateinit var updateManager: com.gratia.music.updater.UpdateManager
        private set

    lateinit var recommendationManager: com.gratia.music.data.repository.RecommendationManager
        private set

    lateinit var providerManager: com.gratia.music.provider.ProviderManager
        private set

    lateinit var downloadManager: com.gratia.music.download.DownloadManager
        private set

    lateinit var downloadStateHolder: com.gratia.music.download.DownloadStateHolder
        private set

    lateinit var playbackHistoryRepository: com.gratia.music.data.repository.PlaybackHistoryRepository
        private set

    /**
     * Whether a MediaStore scan has already run in this process. Home used to
     * re-scan on every visit; the walk is gated on this now. Not persisted —
     * a fresh process should scan once.
     */
    @Volatile
    var hasScannedLocalMusicThisProcess: Boolean = false

    @Volatile
    var hasRunAudioCacheMaintenanceThisProcess: Boolean = false

    @Volatile
    var hasPreloadedBrowseArtworkThisProcess: Boolean = false

    // App-scoped tab caches so bottom-tab switches paint warm state immediately on frame 1.
    @Volatile
    var cachedTopPicksSeeds: List<String>? = null

    @Volatile
    var cachedTopPicks: List<com.gratia.music.data.model.SongEntity> = emptyList()

    @Volatile
    var cachedTodayStatsVersion: Long = -1L

    @Volatile
    var cachedTodayStats: Triple<Long, List<com.gratia.music.data.model.ArtistListenSummary>, com.gratia.music.data.model.SongEntity?>? = null

    @Volatile
    var cachedSearchKey: String? = null

    @Volatile
    var cachedSearchResponse: com.gratia.music.provider.RemoteSearchResponse? = null

    /** Process-lifetime scope for one-shot application-level work. */
    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    lateinit var onlineDataEnabledState: StateFlow<Boolean>
        private set

    /**
     * App-scoped live snapshot of Room songs and their verified offline availability so
     * switching between Home, Library, and Search paints immediately without re-probing
     * every local/downloaded URI per tab visit.
     */
    lateinit var allSongsState: StateFlow<List<com.gratia.music.data.model.SongEntity>>
        private set

    lateinit var offlinePlayableIdsState: StateFlow<Set<String>>
        private set

    lateinit var mostPlayedState: StateFlow<List<com.gratia.music.data.model.SongEntity>>
        private set

    lateinit var favoritesState: StateFlow<List<com.gratia.music.data.model.SongEntity>>
        private set

    lateinit var recentlyDownloadedState: StateFlow<List<com.gratia.music.data.model.SongEntity>>
        private set

    lateinit var recentHistoryState: StateFlow<List<com.gratia.music.data.model.PlaybackHistoryEntity>>
        private set

    lateinit var userProfileState: StateFlow<com.gratia.music.data.model.UserProfileEntity?>
        private set

    lateinit var playlistsState: StateFlow<List<com.gratia.music.data.model.PlaylistEntity>>
        private set

    lateinit var savedArtistsState: StateFlow<List<com.gratia.music.data.model.SavedArtistEntity>>
        private set

    lateinit var savedAlbumsState: StateFlow<List<com.gratia.music.data.model.SavedAlbumEntity>>
        private set

    lateinit var cachedLyricsSongCountState: StateFlow<Int>
        private set

    lateinit var lyricsVersionCountState: StateFlow<Int>
        private set

    lateinit var verifiedCachedAudioState: StateFlow<List<com.gratia.music.data.model.CachedAudioEntity>>
        private set

    lateinit var searchHistoryEntriesState: StateFlow<List<com.gratia.music.data.SettingsDataStore.SearchHistoryEntry>>
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = GratiaDatabase.getInstance(this)
        preloadManager = com.gratia.music.player.PreloadManager(this)
        com.gratia.music.data.network.ArtistImageFetcher.init(this)
        // Before any screen can ask: the remote catalogue's offline handling
        // reads this on first composition.
        com.gratia.music.data.network.NetworkMonitor.initialize(this)
        
        providerManager = com.gratia.music.provider.ProviderManager(this)
        val settingsDataStore = com.gratia.music.data.SettingsDataStore(this)
        onlineDataEnabledState = settingsDataStore.onlineDataEnabledFlow
            .stateIn(appScope, SharingStarted.Eagerly, true)
        allSongsState = database.songDao().getAllSongs()
            .stateIn(appScope, SharingStarted.WhileSubscribed(30_000L), emptyList())
        offlinePlayableIdsState = kotlinx.coroutines.flow.flow {
            allSongsState.collect { songs ->
                val playableIds = songs
                    .filter { com.gratia.music.data.local.LocalAudioAvailability.isAudioPlayableOffline(it, this@GratiaApp) }
                    .mapTo(HashSet()) { it.id }
                emit(playableIds)
            }
        }
            .flowOn(Dispatchers.IO)
            .stateIn(appScope, SharingStarted.WhileSubscribed(30_000L), emptySet())

        updateManager = com.gratia.music.updater.UpdateManager(this)
        
        downloadStateHolder = com.gratia.music.download.DownloadStateHolder()
        downloadManager = com.gratia.music.download.DownloadManager(this, downloadStateHolder)

        playbackHistoryRepository = com.gratia.music.data.repository.PlaybackHistoryRepository(
            database.playbackHistoryDao()
        )
        mostPlayedState = database.songDao().getMostPlayed(50)
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        favoritesState = database.songDao().getFavorites()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        recentlyDownloadedState = database.songDao().getRecentlyDownloaded(10)
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        recentHistoryState = playbackHistoryRepository.recent(20)
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        userProfileState = database.userProfileDao().getProfile()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), null)
        playlistsState = database.playlistDao().getAllPlaylists()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        savedArtistsState = database.savedArtistDao().getAllSavedArtists()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        savedAlbumsState = database.savedAlbumDao().getAllSavedAlbums()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        cachedLyricsSongCountState = database.lyricsDao().getCachedLyricsSongCount()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), 0)
        lyricsVersionCountState = database.lyricsDao().getLyricsVersionCount()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), 0)
        verifiedCachedAudioState = com.gratia.music.player.PlaybackAudioCache.getInstance(this)
            .observeVerifiedCachedSongs()
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        searchHistoryEntriesState = settingsDataStore.searchHistoryEntriesFlow
            .stateIn(appScope, SharingStarted.WhileSubscribed(60_000L), emptyList())
        
        playerManager = PlayerManager(this)
        
        val lyricsRepo = com.gratia.music.data.repository.LyricsRepository(database.lyricsDao())
        lyricsManager = com.gratia.music.lyrics.LyricsManager(playerManager, lyricsRepo)
        
        recommendationManager = com.gratia.music.data.repository.RecommendationManager(
            database.songDao(),
            database.listeningEventDao(),
            database.playbackHistoryDao()
        )

        val eqRepo = EqualizerRepository(this)
        equalizerManager = EqualizerManager(eqRepo)
        
        sleepTimerManager = com.gratia.music.player.SleepTimerManager(playerManager)

        // Updates are manual now. This app used to enqueue a periodic update
        // check on every cold start, which is why simply opening Gratia could
        // start a background update flow nobody asked for. The schedule is
        // retired here rather than only stopped from being created: a device
        // that installed an earlier build still has the periodic work on disk,
        // and WorkManager would happily keep running it after the upgrade.
        com.gratia.music.updater.UpdateCheckWorker.cancelLegacySchedule(this)

        // Obsolete preferences (the Smart Update toggle and its onboarding flag)
        // are dropped once, so a stale "enabled" value from an older install can
        // never resurrect a feature that no longer exists.
        appScope.launch {
            settingsDataStore.clearObsoleteUpdatePreferences()
            downloadManager.reconcileDownloads()
        }
    }

    /**
     * Every image in the app goes through this loader, and it exists for one
     * rule: a cover URL is asked for at the size it is actually drawn at.
     * [ArtworkSizeMapper] rewrites the provider's thumbnail size token to the
     * size Coil resolved for the request, so a surface that forgot to size its
     * own request still gets a sharp rendition instead of a stretched
     * thumbnail.
     */
    override fun newImageLoader(): ImageLoader =
        com.gratia.music.artwork.GratiaImageLoader.build(this)

    companion object {
        lateinit var instance: GratiaApp
            private set

        fun instanceOrNull(): GratiaApp? = if (::instance.isInitialized) instance else null
    }
}

