package com.gratia.music.download

import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.LinkedHashMap

/**
 * Lightweight UI metadata for an active/recent download so any surface
 * (Home status sheet, notification, song menu) can show title, artist,
 * and real byte counts even when the triggering card leaves composition.
 */
data class DownloadMetadata(
    val key: String,
    val songId: String = "",
    val title: String = "",
    val artist: String = "",
    val artworkUrl: String? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
    val acknowledged: Boolean = false,
)

/**
 * Snapshot of one tracked download for the Download Manager UI.
 */
data class DownloadItemEntry(
    val key: String,
    val state: DownloadState,
    val metadata: DownloadMetadata?,
) {
    val title: String
        get() = when (state) {
            is DownloadState.Downloading -> state.title.ifBlank { metadata?.title.orEmpty() }
            else -> metadata?.title.orEmpty()
        }.ifBlank { key }

    val artist: String
        get() = when (state) {
            is DownloadState.Downloading -> state.artist.ifBlank { metadata?.artist.orEmpty() }
            else -> metadata?.artist.orEmpty()
        }

    val artworkUrl: String? get() = metadata?.artworkUrl
    val songId: String get() = metadata?.songId.orEmpty()
}

/**
 * Aggregate batch status powering the conditional top-bar indicator beside Profile.
 */
data class DownloadBatchSummary(
    val activeCount: Int = 0,
    val resolvingCount: Int = 0,
    val downloadingCount: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val unacknowledgedCompletedCount: Int = 0,
    val unacknowledgedFailedCount: Int = 0,
    val overallProgress: Float? = null,
    val totalBytesDownloaded: Long = 0L,
    val totalBytesExpected: Long? = null,
    val hasActiveDownloads: Boolean = false,
    val hasUnacknowledgedResults: Boolean = false,
    val shouldShowIndicator: Boolean = false,
)

/**
 * Where a remote track stands with respect to being on this device.
 *
 * Distinct from [SongEntity.isDownloaded], which is the *persisted* fact about
 * a finished download. A download in flight is real to the user — they tapped
 * a button and are owed a progress bar — but has nothing to persist yet, and a
 * failed attempt must never be allowed to look like either.
 */
sealed interface DownloadState {

    /** No download exists and none is running. */
    data object NotDownloaded : DownloadState

    /**
     * The worker has the track but its stream has not been resolved yet.
     * Distinct from [Downloading] because the two fail differently and take
     * different times: resolution is a lookup that can refuse a bot-checking
     * client for seconds, fetching is a transfer with a percentage.
     */
    data object Resolving : DownloadState

    /**
     * Bytes are being fetched. [progress] is 0..1 when the response carries a
     * content length, and null when it does not — the UI shows a real
     * percentage in the first case and indeterminate progress with actual bytes
     * in the second, never an invented percentage.
     */
    data class Downloading(
        val progress: Float?,
        val bytesDownloaded: Long = 0L,
        val totalBytes: Long? = null,
        val title: String = "",
        val artist: String = "",
    ) : DownloadState

    /** Complete, on disk, playable offline. */
    data object Downloaded : DownloadState

    /** The attempt failed; partial bytes were cleaned up. Retry is safe. */
    data class Failed(val message: String) : DownloadState
}

class DownloadStateHolder {

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()

    private val _metadata = MutableStateFlow<Map<String, DownloadMetadata>>(emptyMap())
    val metadata: StateFlow<Map<String, DownloadMetadata>> = _metadata.asStateFlow()

    private val _batchSummary = MutableStateFlow(DownloadBatchSummary())
    val batchSummary: StateFlow<DownloadBatchSummary> = _batchSummary.asStateFlow()

    private val _managerItems = MutableStateFlow<List<DownloadItemEntry>>(emptyList())
    val managerItems: StateFlow<List<DownloadItemEntry>> = _managerItems.asStateFlow()

    private val stateLock = Any()

    /** The state of [key], defaulting to [DownloadState.NotDownloaded]. */
    fun stateFor(key: String): DownloadState =
        _states.value[key] ?: DownloadState.NotDownloaded

    fun metadataFor(key: String): DownloadMetadata? = _metadata.value[key]

    fun recordMetadata(
        key: String,
        songId: String = "",
        title: String = "",
        artist: String = "",
        artworkUrl: String? = null,
        acknowledged: Boolean? = null,
    ) {
        if (title.isBlank() && songId.isBlank() && acknowledged == null) return
        synchronized(stateLock) {
            _metadata.update { current ->
                val prev = current[key]
                current + (key to DownloadMetadata(
                    key = key,
                    songId = songId.ifBlank { prev?.songId.orEmpty() },
                    title = title.ifBlank { prev?.title.orEmpty() },
                    artist = artist.ifBlank { prev?.artist.orEmpty() },
                    artworkUrl = artworkUrl ?: prev?.artworkUrl,
                    startedAtMs = prev?.startedAtMs ?: System.currentTimeMillis(),
                    acknowledged = acknowledged ?: prev?.acknowledged ?: false,
                ))
            }
            recomputeDerivedLocked()
        }
    }

    fun setResolving(
        key: String,
        title: String = "",
        artist: String = "",
        songId: String = "",
        artworkUrl: String? = null,
    ) {
        synchronized(stateLock) {
            recordMetadataLocked(
                key = key,
                songId = songId,
                title = title,
                artist = artist,
                artworkUrl = artworkUrl,
                acknowledged = false,
                refreshTimestamp = true,
            )
            _states.update { it + (key to DownloadState.Resolving) }
            recomputeDerivedLocked()
        }
    }

    fun setDownloading(
        key: String,
        progress: Float?,
        bytesDownloaded: Long = 0L,
        totalBytes: Long? = null,
        title: String = "",
        artist: String = "",
    ) {
        synchronized(stateLock) {
            val prevState = _states.value[key]
            val isFreshStart = prevState == null ||
                prevState is DownloadState.NotDownloaded ||
                prevState is DownloadState.Downloaded ||
                prevState is DownloadState.Failed
            recordMetadataLocked(
                key = key,
                title = title,
                artist = artist,
                acknowledged = false,
                refreshTimestamp = isFreshStart,
            )
            val meta = _metadata.value[key]
            _states.update {
                it + (key to DownloadState.Downloading(
                    progress = progress?.coerceIn(0f, 1f),
                    bytesDownloaded = bytesDownloaded.coerceAtLeast(0L),
                    totalBytes = totalBytes?.takeIf { t -> t > 0L },
                    title = title.ifBlank { meta?.title.orEmpty() },
                    artist = artist.ifBlank { meta?.artist.orEmpty() },
                ))
            }
            recomputeDerivedLocked()
        }
    }

    fun setDownloaded(key: String, markUnacknowledged: Boolean = true) {
        synchronized(stateLock) {
            if (markUnacknowledged) {
                recordMetadataLocked(key = key, acknowledged = false)
            } else {
                val existingAck = _metadata.value[key]?.acknowledged
                if (existingAck == null) {
                    recordMetadataLocked(key = key, acknowledged = true)
                }
            }
            _states.update { it + (key to DownloadState.Downloaded) }
            recomputeDerivedLocked()
        }
    }

    fun setFailed(key: String, message: String, markUnacknowledged: Boolean = true) {
        synchronized(stateLock) {
            recordMetadataLocked(key = key, acknowledged = !markUnacknowledged)
            _states.update { it + (key to DownloadState.Failed(message)) }
            recomputeDerivedLocked()
        }
    }

    fun clear(key: String) {
        synchronized(stateLock) {
            _states.update { it - key }
            _metadata.update { it - key }
            recomputeDerivedLocked()
        }
    }

    /** Marks all currently completed and failed downloads as seen by the user. */
    fun acknowledgeFinished() {
        synchronized(stateLock) {
            val statesSnapshot = _states.value
            _metadata.update { current ->
                val updated = LinkedHashMap(current)
                for ((key, state) in statesSnapshot) {
                    if (state is DownloadState.Downloaded || state is DownloadState.Failed) {
                        val prev = updated[key]
                        updated[key] = (prev ?: DownloadMetadata(key = key)).copy(acknowledged = true)
                    }
                }
                updated
            }
            recomputeDerivedLocked()
        }
    }

    /**
     * Dismisses finished results from the Download Manager sheet while keeping
     * completed `Downloaded` state intact in the ledger and active downloads untouched.
     */
    fun clearFinished() {
        synchronized(stateLock) {
            val failedKeys = _states.value
                .filterValues { it is DownloadState.Failed }
                .keys
            val downloadedKeys = _states.value
                .filterValues { it is DownloadState.Downloaded }
                .keys
            if (failedKeys.isNotEmpty()) {
                _states.update { it - failedKeys }
                _metadata.update { it - failedKeys }
            }
            if (downloadedKeys.isNotEmpty()) {
                _metadata.update { current ->
                    val updated = LinkedHashMap(current)
                    for (key in downloadedKeys) {
                        val prev = updated[key]
                        updated[key] = (prev ?: DownloadMetadata(key = key)).copy(acknowledged = true)
                    }
                    updated
                }
            }
            recomputeDerivedLocked()
        }
    }

    private fun recordMetadataLocked(
        key: String,
        songId: String = "",
        title: String = "",
        artist: String = "",
        artworkUrl: String? = null,
        acknowledged: Boolean? = null,
        refreshTimestamp: Boolean = false,
    ) {
        _metadata.update { current ->
            val prev = current[key]
            val ts = if (refreshTimestamp) System.currentTimeMillis() else (prev?.startedAtMs ?: System.currentTimeMillis())
            current + (key to DownloadMetadata(
                key = key,
                songId = songId.ifBlank { prev?.songId.orEmpty() },
                title = title.ifBlank { prev?.title.orEmpty() },
                artist = artist.ifBlank { prev?.artist.orEmpty() },
                artworkUrl = artworkUrl ?: prev?.artworkUrl,
                startedAtMs = ts,
                acknowledged = acknowledged ?: prev?.acknowledged ?: false,
            ))
        }
    }

    private fun recomputeDerivedLocked() {
        val currentStates = _states.value
        val currentMeta = _metadata.value

        var resolvingCount = 0
        var downloadingCount = 0
        var completedCount = 0
        var failedCount = 0
        var unackCompleted = 0
        var unackFailed = 0
        var totalDownloadedBytes = 0L
        var totalExpectedBytes = 0L
        var hasKnownTotalForAllActive = false
        var missingExpectedSize = false
        var progressSum = 0f
        var progressCount = 0

        val items = ArrayList<DownloadItemEntry>(currentStates.size)

        for ((key, state) in currentStates) {
            val meta = currentMeta[key]
            when (state) {
                is DownloadState.Resolving -> {
                    resolvingCount++
                    missingExpectedSize = true
                    items.add(DownloadItemEntry(key, state, meta))
                }
                is DownloadState.Downloading -> {
                    downloadingCount++
                    totalDownloadedBytes += state.bytesDownloaded
                    val total = state.totalBytes
                    if (total != null && total > 0L) {
                        hasKnownTotalForAllActive = true
                        totalExpectedBytes += total
                    } else {
                        missingExpectedSize = true
                    }
                    state.progress?.let {
                        progressSum += it
                        progressCount++
                    }
                    items.add(DownloadItemEntry(key, state, meta))
                }
                is DownloadState.Downloaded -> {
                    completedCount++
                    if (meta?.acknowledged != true) {
                        unackCompleted++
                    }
                    if (meta?.acknowledged != true) {
                        items.add(DownloadItemEntry(key, state, meta))
                    }
                }
                is DownloadState.Failed -> {
                    failedCount++
                    if (meta?.acknowledged != true) {
                        unackFailed++
                    }
                    items.add(DownloadItemEntry(key, state, meta))
                }
                is DownloadState.NotDownloaded -> Unit
            }
        }

        val activeCount = resolvingCount + downloadingCount
        val overallProgress: Float? = when {
            activeCount == 0 -> null
            !missingExpectedSize && hasKnownTotalForAllActive && totalExpectedBytes > 0L ->
                (totalDownloadedBytes.toDouble() / totalExpectedBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            resolvingCount == 0 && progressCount == downloadingCount && progressCount > 0 ->
                (progressSum / progressCount).coerceIn(0f, 1f)
            else -> null
        }

        items.sortWith(
            compareBy<DownloadItemEntry> { entry ->
                when (entry.state) {
                    is DownloadState.Downloading -> 0
                    is DownloadState.Resolving -> 1
                    is DownloadState.Failed -> 2
                    is DownloadState.Downloaded -> 3
                    is DownloadState.NotDownloaded -> 4
                }
            }.thenByDescending { it.metadata?.startedAtMs ?: 0L }
        )

        val hasActive = activeCount > 0
        val hasUnack = unackCompleted > 0 || unackFailed > 0

        _managerItems.value = items
        _batchSummary.value = DownloadBatchSummary(
            activeCount = activeCount,
            resolvingCount = resolvingCount,
            downloadingCount = downloadingCount,
            completedCount = completedCount,
            failedCount = failedCount,
            unacknowledgedCompletedCount = unackCompleted,
            unacknowledgedFailedCount = unackFailed,
            overallProgress = overallProgress,
            totalBytesDownloaded = totalDownloadedBytes,
            totalBytesExpected = totalExpectedBytes.takeIf { !missingExpectedSize && it > 0L },
            hasActiveDownloads = hasActive,
            hasUnacknowledgedResults = hasUnack,
            shouldShowIndicator = hasActive || hasUnack,
        )
    }
}

/**
 * The stable identity a download is keyed by.
 *
 * Two downloads of "the same song" must not silently produce two files, and a
 * download must never overwrite an unrelated local file that happens to share
 * title and artist — so the key is the remote recording identity, not a name.
 * For a YouTube track that is the videoId; the entity's own id is `ytm_<id>`,
 * from which the key is derived, and a scanned local file has no remote
 * identity and can never reach this code path.
 */
fun SongEntity.downloadKey(): String = providerTrackId ?: id.removePrefix("ytm_")
