package com.gratia.music.lyrics

import android.util.Log
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.LyricsRepository
import com.gratia.music.player.PlayerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Singleton manager for Lyrics state.
 * Observes track changes and orchestrates lyrics fetching, caching, and state updates.
 */
class LyricsManager internal constructor(
    private val currentSongFlow: StateFlow<SongEntity?>,
    private val queueFlow: StateFlow<List<SongEntity>>,
    private val lyricsRepository: LyricsRepository,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(
        playerManager: PlayerManager,
        lyricsRepository: LyricsRepository,
    ) : this(
        currentSongFlow = playerManager.currentSong,
        queueFlow = playerManager.queue,
        lyricsRepository = lyricsRepository,
    )

    private val TAG = "LyricsManager"
    private val scope = CoroutineScope(mainDispatcher + SupervisorJob())

    private val _currentLyrics = MutableStateFlow<LyricsEntity?>(null)
    val currentLyrics: StateFlow<LyricsEntity?> = _currentLyrics.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    sealed interface ExplicitRefreshResult {
        data object InProgress : ExplicitRefreshResult
        data object Offline : ExplicitRefreshResult
        data class Refreshed(val providerName: String) : ExplicitRefreshResult
        data object NoNewLyrics : ExplicitRefreshResult
        data object Failed : ExplicitRefreshResult
    }

    init {
        scope.launch {
            currentSongFlow.collectLatest { song ->
                if (song != null) {
                    // Never allow previous track's lyrics to stay visible after switching songs.
                    if (_currentLyrics.value?.songId != song.id) {
                        _currentLyrics.value = null
                    }
                    // Show validated cached lyrics for *this* song before hitting the network.
                    val cached = runCatching {
                        lyricsRepository.getLyricsOnce(song.id)
                    }.getOrNull()
                    if (currentSongFlow.value?.id == song.id) {
                        _currentLyrics.value = cached
                    }
                    fetchLyricsForSong(song, forceRefresh = false)
                    prefetchNextSongLyrics(song)
                } else {
                    _currentLyrics.value = null
                    _error.value = null
                    _isLoading.value = false
                }
            }
        }
    }

    private suspend fun fetchLyricsForSong(song: SongEntity, forceRefresh: Boolean) {
        val hasCachedForSong = _currentLyrics.value?.songId == song.id && _currentLyrics.value != null
        _isLoading.value = !hasCachedForSong || forceRefresh
        _error.value = null

        try {
            val lyrics = lyricsRepository.getLyrics(song, forceRefresh)
            if (currentSongFlow.value?.id == song.id) {
                if (lyrics != null) {
                    _currentLyrics.value = lyrics
                } else {
                    // Never wipe out already-valid cached lyrics for the same song if a refresh failed.
                    val fallbackCached = runCatching { lyricsRepository.getLyricsOnce(song.id) }.getOrNull()
                    _currentLyrics.value = fallbackCached
                    if (fallbackCached == null) {
                        _error.value = "No lyrics found"
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { Log.e(TAG, "Error fetching lyrics", e) }
            if (currentSongFlow.value?.id == song.id) {
                _error.value = "Failed to fetch lyrics"
                val fallbackCached = runCatching { lyricsRepository.getLyricsOnce(song.id) }.getOrNull()
                if (fallbackCached != null) {
                    _currentLyrics.value = fallbackCached
                } else if (_currentLyrics.value?.songId != song.id) {
                    _currentLyrics.value = null
                }
            }
        } finally {
            if (currentSongFlow.value?.id == song.id) {
                _isLoading.value = false
            }
        }
    }

    private fun prefetchNextSongLyrics(currentSong: SongEntity) {
        scope.launch(ioDispatcher) {
            val queue = queueFlow.value
            val currentIndex = queue.indexOfFirst { it.id == currentSong.id }
            if (currentIndex != -1 && currentIndex + 1 < queue.size) {
                val nextSong = queue[currentIndex + 1]
                val local = lyricsRepository.getLyricsOnce(nextSong.id)
                if (local == null) {
                    try {
                        lyricsRepository.getLyrics(nextSong, forceRefresh = false)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        runCatching { Log.e(TAG, "Failed to prefetch lyrics for next song", e) }
                    }
                }
            }
        }
    }

    fun refreshLyrics() {
        val song = currentSongFlow.value ?: return
        scope.launch {
            refreshLyricsExplicitFor(song)
        }
    }

    suspend fun refreshLyricsExplicit(): ExplicitRefreshResult {
        val song = currentSongFlow.value ?: return ExplicitRefreshResult.NoNewLyrics
        return refreshLyricsExplicitFor(song)
    }

    private suspend fun refreshLyricsExplicitFor(song: SongEntity): ExplicitRefreshResult {
        if (!_isRefreshing.compareAndSet(expect = false, update = true)) {
            return ExplicitRefreshResult.InProgress
        }
        return try {
            val outcome = lyricsRepository.refreshLyricsExplicit(song)
            when (outcome) {
                is LyricsRepository.ExplicitRefreshOutcome.Offline -> ExplicitRefreshResult.Offline
                is LyricsRepository.ExplicitRefreshOutcome.ManualOverrideActive ->
                    ExplicitRefreshResult.NoNewLyrics
                is LyricsRepository.ExplicitRefreshOutcome.NoNewLyricsFound -> {
                    if (currentSongFlow.value?.id == song.id && _currentLyrics.value == null && outcome.existing != null) {
                        _currentLyrics.value = outcome.existing
                    }
                    ExplicitRefreshResult.NoNewLyrics
                }
                is LyricsRepository.ExplicitRefreshOutcome.Updated -> {
                    if (currentSongFlow.value?.id == song.id) {
                        _currentLyrics.value = outcome.lyrics
                        _error.value = null
                    }
                    ExplicitRefreshResult.Refreshed(outcome.providerName)
                }
                is LyricsRepository.ExplicitRefreshOutcome.Failed -> ExplicitRefreshResult.Failed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "refreshLyricsExplicit failed: ${e.message}") }
            ExplicitRefreshResult.Failed
        } finally {
            _isRefreshing.value = false
        }
    }

    fun saveLyrics(text: String, isActive: Boolean = true) {
        val song = currentSongFlow.value ?: return
        scope.launch {
            lyricsRepository.saveManualLyrics(song.id, text, isActive)
            fetchLyricsForSong(song, forceRefresh = false)
        }
    }

    fun saveLyrics(text: String, isSynced: Boolean, isWordLevel: Boolean, isActive: Boolean) {
        val song = currentSongFlow.value ?: return
        scope.launch {
            lyricsRepository.saveManualLyrics(song.id, text, isSynced, isWordLevel, isActive)
            fetchLyricsForSong(song, forceRefresh = false)
        }
    }

    fun deleteLyrics(provider: String? = null) {
        val song = currentSongFlow.value ?: return
        scope.launch {
            lyricsRepository.deleteLyrics(song.id, provider)
            fetchLyricsForSong(song, forceRefresh = false)
        }
    }

    suspend fun getAllLyricsForCurrentSong(): List<LyricsEntity> {
        val song = currentSongFlow.value ?: return emptyList()
        return lyricsRepository.getAllLyricsForSong(song.id)
    }

    fun setActiveLyrics(provider: String) {
        val song = currentSongFlow.value ?: return
        scope.launch {
            lyricsRepository.setActiveLyrics(song.id, provider)
            fetchLyricsForSong(song, forceRefresh = false)
        }
    }

    fun setOffset(offsetMs: Long) {
        val song = currentSongFlow.value ?: return
        scope.launch {
            lyricsRepository.updateOffset(song.id, offsetMs)
            fetchLyricsForSong(song, forceRefresh = false)
        }
    }
}
