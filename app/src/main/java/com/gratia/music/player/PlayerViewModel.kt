package com.gratia.music.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.toSongEntity
import com.gratia.music.download.downloadKey
import com.gratia.music.data.model.hasRemoteIdentity
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.repository.LyricsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * ViewModel connecting PlayerManager to Compose UI.
 * Singleton-like: one instance shared across all screens.
 */
class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    val playerManager = GratiaApp.instance.playerManager

    private val songRepository = SongRepository(
        GratiaApp.instance.database.songDao()
    )
    private val playlistDao = GratiaApp.instance.database.playlistDao()
    private val lyricsManager = GratiaApp.instance.lyricsManager
    val sleepTimerManager = GratiaApp.instance.sleepTimerManager

    val currentSong = playerManager.currentSong
    val isPlaying = playerManager.isPlaying
    val currentTimeMs = playerManager.currentTimeMs
    val durationMs = playerManager.durationMs
    val queue = playerManager.queue
    val queueEntries = playerManager.queueEntries
    val playbackContextTitle = playerManager.playbackContextTitle
    val shuffleEnabled = playerManager.shuffleEnabled
    val repeatMode = playerManager.repeatMode
    val autoplayEnabled = playerManager.autoplayEnabled
    /** State of the AutoPlay machinery for the queue screen's section. */
    val autoplayStatus = playerManager.autoplayStatus
    /** How many AutoPlay suggestions are queued and still ahead. */
    val autoplayQueuedCount = playerManager.autoplayQueuedCount
    /** Where the current session started — the one source for the context line. */
    val playbackOrigin = playerManager.playbackOrigin
    val history = playerManager.history
    val playbackError = playerManager.playbackError
    val audioFormat = playerManager.audioFormat
    /** Whether the playing stream was actually swapped in by a quality upgrade. */
    val isUpgradedStream = playerManager.isUpgradedStream
    /** True while a better-rendition search is running for the current track. */
    val isUpgradeOptimizing = playerManager.isUpgradeOptimizing
    val currentQueueIndex = playerManager.currentQueueIndexFlow

    /** True while a remote stream is being resolved for the current request. */
    val isResolvingRemote = playerManager.isResolvingRemote

    val songCount = songRepository.getSongCount()
    val playlistCount = playlistDao.getPlaylistCount()

    /**
     * How the player is presented right now — the one source of truth every
     * surface reads. Deliberately independent of playback: collapsing is a
     * presentation change, and the audio service continues regardless.
     * See [PlayerPresentationState].
     */
    private val _presentation = MutableStateFlow<PlayerPresentationState>(PlayerPresentationState.Collapsed)
    val presentation: StateFlow<PlayerPresentationState> = _presentation.asStateFlow()

    /** Convenience read for non-compose call sites. */
    val isPlayerExpanded: Boolean get() = _presentation.value is PlayerPresentationState.Expanded

    private val _lyricsOverlayOpen = MutableStateFlow(false)
    val lyricsOverlayOpen: StateFlow<Boolean> = _lyricsOverlayOpen.asStateFlow()

    val currentLyrics: StateFlow<LyricsEntity?> = lyricsManager.currentLyrics
    val isLyricsLoading: StateFlow<Boolean> = lyricsManager.isLoading
    val isLyricsRefreshing: StateFlow<Boolean> = lyricsManager.isRefreshing

    val loadState = playerManager.loadState
    val loadingSongId = playerManager.loadingSongId

    val sleepTimerActive = sleepTimerManager.isActive
    val sleepTimerRemainingMs = sleepTimerManager.remainingMs
    val sleepTimerDurationMs = sleepTimerManager.durationMs
    val sleepTimerAction = sleepTimerManager.action

    private val _favoriteSongIds = MutableStateFlow<Set<String>>(emptySet())
    val favoriteSongIds: StateFlow<Set<String>> = _favoriteSongIds.asStateFlow()

    private val _librarySongIds = MutableStateFlow<Set<String>>(emptySet())
    val librarySongIds: StateFlow<Set<String>> = _librarySongIds.asStateFlow()

    private val _trackCredits = MutableStateFlow<List<com.gratia.music.data.repository.ContributorInfo>>(emptyList())
    val trackCredits: StateFlow<List<com.gratia.music.data.repository.ContributorInfo>> = _trackCredits.asStateFlow()

    private val _trackCreditSources = MutableStateFlow<List<String>>(emptyList())
    val trackCreditSources: StateFlow<List<String>> = _trackCreditSources.asStateFlow()

    private var artistObserverJob: kotlinx.coroutines.Job? = null
    private val pendingRemovalJobs = mutableMapOf<String, kotlinx.coroutines.Job>()

    init {
        viewModelScope.launch {
            songRepository.getFavorites().collectLatest { favs ->
                _favoriteSongIds.value = favs.map { it.id }.toSet()
            }
        }
        viewModelScope.launch {
            GratiaApp.instance.allSongsState.collectLatest { songs ->
                _librarySongIds.value = songs.mapTo(HashSet()) { it.id }
            }
        }
        
        viewModelScope.launch {
            currentSong.collectLatest { song ->
                artistObserverJob?.cancel()
                if (song != null) {
                    _trackCredits.value = emptyList()
                    _trackCreditSources.value = emptyList()

                    val bundle = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        com.gratia.music.data.repository.TrackCreditsRepository
                            .resolveCredits(GratiaApp.instance, song)
                    }
                    if (currentSong.value?.id != song.id) return@collectLatest
                    _trackCredits.value = bundle.contributors
                    _trackCreditSources.value = bundle.sources

                    val artists = com.gratia.music.utils.ArtistParser.parseArtists(song)
                    val namesToObserve = (artists + bundle.contributors.map { it.name })
                        .filter { it.isNotBlank() && !com.gratia.music.utils.ArtistParser.isUnknownArtistName(it) }
                        .distinct()
                    if (namesToObserve.isNotEmpty()) {
                        // Observe local ArtistEntity image overrides for credits portraits without altering roles.
                        artistObserverJob = viewModelScope.launch {
                            val artistDao = GratiaApp.instance.database.artistDao()
                            namesToObserve.forEach { artistName ->
                                launch {
                                    artistDao.getArtistByNameFlow(artistName).collectLatest { entity ->
                                        if (entity != null) {
                                            val overriddenImageUrl = entity.localPicturePath ?: entity.pictureUrl
                                            if (overriddenImageUrl != null) {
                                                val updatedCredits = _trackCredits.value.map { credit ->
                                                    if (credit.name.equals(artistName, ignoreCase = true)) {
                                                        credit.copy(pictureUrl = overriddenImageUrl)
                                                    } else {
                                                        credit
                                                    }
                                                }
                                                _trackCredits.value = updatedCredits
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    _trackCredits.value = emptyList()
                    _trackCreditSources.value = emptyList()
                }
            }
        }
        
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(10000L)
                if (isPlaying.value) {
                    val id = currentSong.value?.id
                    if (id != null) {
                        songRepository.incrementListenTime(id, 10000L)
                    }
                }
            }
        }
    }

    fun refreshLyrics(force: Boolean = true) {
        if (force) {
            lyricsManager.refreshLyrics()
        }
    }

    suspend fun refreshCurrentLyrics(): com.gratia.music.lyrics.LyricsManager.ExplicitRefreshResult =
        lyricsManager.refreshLyricsExplicit()

    fun addToLibrary(song: SongEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            songRepository.insertSongIfAbsent(song)
        }
    }

    /**
     * Save manual lyrics with auto-detected format from content.
     */
    fun saveManualLyrics(text: String, isActive: Boolean = true) {
        lyricsManager.saveLyrics(text, isActive)
    }

    /**
     * Legacy save with explicit format flags.
     */
    fun saveManualLyrics(text: String, isSynced: Boolean, isWordLevel: Boolean, isActive: Boolean) {
        lyricsManager.saveLyrics(text, isSynced, isWordLevel, isActive)
    }

    fun updateLyricsOffset(offsetMs: Long) {
        lyricsManager.setOffset(offsetMs)
    }

    fun deleteLyrics(provider: String? = null) {
        lyricsManager.deleteLyrics(provider)
    }

    suspend fun getAllLyricsForCurrentSong(): List<com.gratia.music.data.model.LyricsEntity> {
        return lyricsManager.getAllLyricsForCurrentSong()
    }

    fun setActiveLyrics(provider: String) {
        lyricsManager.setActiveLyrics(provider)
    }

    /**
     * Starts a track.
     *
     * Deliberately does *not* touch the track's play count: selecting a song is
     * not listening to it. A play is recorded later, by the player, once enough
     * of the track has actually been heard (spec 14) — the old tap-time
     * increment made "Most Played" a list of everything that was ever opened.
     */
    fun playSong(
        song: SongEntity,
        songQueue: List<SongEntity>,
        origin: PlaybackOrigin = PlaybackOrigin.UNKNOWN,
        contextTitle: String? = null,
    ) {
        playerManager.playSong(song, songQueue, origin = origin, contextTitle = contextTitle)
    }

    fun togglePlay() = playerManager.togglePlay()
    fun cancelLoadingPlayback(songId: String? = null) = playerManager.cancelLoadingPlayback(songId)
    fun pause() = playerManager.pause()
    fun resume() = playerManager.resume()
    fun seekTo(positionMs: Long) = playerManager.seekTo(positionMs)
    fun nextSong() = playerManager.nextSong()
    fun prevSong() = playerManager.prevSong()
    fun toggleShuffle() = playerManager.toggleShuffle()
    fun cycleRepeatMode() {
        playerManager.cycleRepeatMode()
    }

    fun toggleAutoplay() {
        playerManager.toggleAutoplay()
    }

    fun clearHistory() {
        playerManager.clearHistory()
    }

    fun clearError() = playerManager.clearError()

    /**
     * Collapse → Expanded. Idempotent: a tap on an already-expanded player
     * must not restart its entry animation, so re-expanding is a no-op.
     */
    fun expandPlayer() {
        _presentation.value = PlayerPresentationState.Expanded
    }

    /**
     * Expanded → Collapsed. The single convergence point for every path out
     * of the expanded player — the drag handle, a fast flick, system back —
     * so none of them can leave the two surfaces disagreeing. Idempotent.
     */
    fun collapsePlayer() {
        _presentation.value = PlayerPresentationState.Collapsed
    }

    fun setLyricsOverlayOpen(open: Boolean) {
        _lyricsOverlayOpen.value = open
    }

    fun removeFromQueue(songId: String) = playerManager.removeFromQueue(songId)
    fun removeQueueItemAt(index: Int) = playerManager.removeQueueItemAt(index)
    fun moveInQueue(from: Int, to: Int) = playerManager.moveInQueue(from, to)
    
    fun updateUpcomingQueue(newUpcomingQueue: List<SongEntity>, startIndex: Int) {
        playerManager.updateUpcomingQueue(newUpcomingQueue, startIndex)
    }

    /** Tier-aware variant: rebuilds only the user's rows, keeps the radio tail. */
    fun updateUserQueueUpcoming(newUserQueue: List<SongEntity>, startIndex: Int) {
        playerManager.updateUserQueueUpcoming(newUserQueue, startIndex)
    }

    /** Retry a failed AutoPlay radio fetch (queue section error state). */
    fun retryAutoplay() = playerManager.retryAutoplay()
    fun playFromQueue(index: Int) = playerManager.playFromQueue(index)
    fun clearQueue() = playerManager.clearQueue()
    
    fun startSleepTimer(minutes: Int, action: com.gratia.music.player.SleepAction) {
        sleepTimerManager.startTimer(minutes, action)
    }
    
    fun stopSleepTimer() {
        sleepTimerManager.stopTimer()
    }

    fun playNext(song: SongEntity) = playerManager.playNext(song)
    fun addToQueue(song: SongEntity) = playerManager.addToQueue(song)

    /**
     * Plays a recorded history entry (spec 23).
     *
     * The timeline row is the record of what played; the track it names is
     * reconstructed from the songs table when it has a row there (a download,
     * a favorite, a local file) and from the remote identity otherwise —
     * exactly what [SongEntity] already carries. A remote entry resolves its
     * stream through the same play path as any catalogue track; a local entry
     * plays its file.
     */
    fun playFromHistory(entry: com.gratia.music.data.model.PlaybackHistoryEntity) {
        viewModelScope.launch {
            val song = songRepository.getSongById(entry.songId)
                ?: entry.toSongEntity()
            playerManager.playSong(
                song,
                listOf(song),
                origin = when (entry.source) {
                    com.gratia.music.data.model.MusicSource.LOCAL.name -> PlaybackOrigin.LOCAL_MUSIC
                    com.gratia.music.data.model.MusicSource.DOWNLOADED_REMOTE.name -> PlaybackOrigin.DOWNLOADS
                    else -> PlaybackOrigin.HOME
                },
            )
        }
    }

    // ── Downloads ────────────────────────────────────────────────────────

    val downloadStates = GratiaApp.instance.downloadStateHolder.states
    val downloadBatchSummary = GratiaApp.instance.downloadStateHolder.batchSummary
    val downloadManagerItems = GratiaApp.instance.downloadStateHolder.managerItems

    fun retryDownloadByKey(key: String) =
        GratiaApp.instance.downloadManager.retryDownload(key)

    fun cancelDownloadByKey(key: String) =
        GratiaApp.instance.downloadManager.cancelDownload(key)

    fun cancelAllActiveDownloads() =
        GratiaApp.instance.downloadManager.cancelAllActiveDownloads()

    fun retryAllFailedDownloads() =
        GratiaApp.instance.downloadManager.retryAllFailedDownloads()

    fun clearFinishedDownloads() =
        GratiaApp.instance.downloadManager.clearFinishedDownloads()

    fun acknowledgeFinishedDownloads() =
        GratiaApp.instance.downloadManager.acknowledgeFinishedDownloads()

    /** The download state of [song], from the stable recording key. */
    fun downloadStateFor(song: SongEntity): com.gratia.music.download.DownloadState {
        if (!song.hasRemoteIdentity()) return com.gratia.music.download.DownloadState.NotDownloaded
        if (song.isDownloaded) return com.gratia.music.download.DownloadState.Downloaded
        return GratiaApp.instance.downloadStateHolder.stateFor(song.downloadKey())
    }

    /** Only remote tracks can be downloaded; local files already are. */
    fun canDownload(song: SongEntity): Boolean =
        song.hasRemoteIdentity() && !song.isDownloaded

    fun downloadSong(song: SongEntity) {
        if (!canDownload(song)) return
        val key = song.downloadKey()
        // Delegate immediately to DownloadManager so UI transitions to Resolving synchronously
        // without racing or short-circuiting the async Room insert + WorkManager enqueue.
        GratiaApp.instance.downloadManager.enqueueDownload(key, song)
    }

    fun cancelDownload(song: SongEntity) {
        if (!song.hasRemoteIdentity()) return
        GratiaApp.instance.downloadManager.cancelDownload(song.downloadKey())
    }

    fun removeDownload(song: SongEntity) {
        if (!song.hasRemoteIdentity()) return
        GratiaApp.instance.downloadManager.removeDownload(song.downloadKey(), song.id)
    }

    fun toggleFavorite(song: SongEntity) {
        val newFavorite = !song.isFavorite
        viewModelScope.launch {
            // Optimistically update the global set
            val currentFavs = _favoriteSongIds.value.toMutableSet()
            if (newFavorite) currentFavs.add(song.id) else currentFavs.remove(song.id)
            _favoriteSongIds.value = currentFavs

            // A remote song has no row in the songs table — it lives in memory
            // only until something makes it worth keeping. Liking it is that
            // something: insert it (stable ytm_ id, no localUri) so the
            // favorite UPDATE lands and the song survives the restart.
            if (song.storageProvider != "local" && newFavorite) {
                songRepository.insertSong(song)
            }

            // 1. Persist to database
            songRepository.toggleFavorite(song.id, newFavorite)

            // 2. Update in-memory currentSong so the UI immediately reflects
            val updatedSong = song.copy(isFavorite = newFavorite)
            if (playerManager.currentSong.value?.id == song.id) {
                playerManager.updateCurrentSongState(updatedSong)
            }

            // 3. Update the song in the queue list as well
            playerManager.updateSongInQueue(song.id, updatedSong)
        }
    }

    fun updateSong(song: SongEntity) {
        viewModelScope.launch {
            songRepository.updateSong(song)
            if (currentSong.value?.id == song.id) {
                // To trigger UI updates if current song is updated
                // The easiest way is to reload or rely on Flow, but PlayerManager might need it
                playerManager.playSong(song, queue.value)
            }
        }
    }
    fun deleteSong(song: SongEntity, onUndoExpired: () -> Unit = {}) {
        pendingRemovalJobs[song.id]?.cancel()
        val job = viewModelScope.launch {
            if (currentSong.value?.id == song.id && playerManager.queue.value.size > 1) {
                playerManager.nextSong()
            }
            // Remove from queue & DB library record only; never blindly unlink external device files.
            playerManager.removeFromQueue(song.id)
            songRepository.deleteSong(song)

            kotlinx.coroutines.delay(4000)
            pendingRemovalJobs.remove(song.id)
            onUndoExpired()
        }
        pendingRemovalJobs[song.id] = job
    }

    fun restoreSong(song: SongEntity) {
        pendingRemovalJobs.remove(song.id)?.cancel()
        viewModelScope.launch {
            songRepository.insertSong(song)
        }
    }
    override fun onCleared() {
        super.onCleared()
        // IMPORTANT: Do NOT call playerManager.release() here.
        // PlayerManager is a singleton owned by GratiaApp.
        // Releasing it here would kill playback when the Activity is recreated.
    }
}
