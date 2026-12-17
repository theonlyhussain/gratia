package com.gratia.music.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import com.gratia.music.GratiaApp
import com.gratia.music.MainActivity
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Gateway for downloading remote music.
 *
 * Dedupe is structural rather than advisory: each recording's download runs as
 * a uniquely-named WorkManager chain — [workNameFor] — guarded against double-tap
 * races via [inFlightEnqueues], while stalled/failed/cancelled WorkManager entries
 * are replaced cleanly instead of silently blocking retries.
 */
class DownloadManager(
    private val context: Context,
    private val stateHolder: DownloadStateHolder,
    private val songDaoProvider: () -> com.gratia.music.data.dao.SongDao = {
        GratiaApp.instance.database.songDao()
    },
) {

    private val workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enqueueGuard = Any()
    private val inFlightEnqueues = mutableSetOf<String>()

    /** The Android download-notification channel, created once on first use. */
    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Progress of music downloads"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    /** Whether the app may post a notification at all (API 33+ runtime grant). */
    fun canPostNotifications(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

    /**
     * Enqueues (or joins) the download for the track identified by [key].
     *
     * When [song] is supplied, its metadata is recorded immediately in
     * [stateHolder] and carried in WorkManager `Data` so the UI and worker
     * never race against a pending Room insert.
     */
    fun enqueueDownload(key: String, song: SongEntity? = null) {
        if (key.isBlank()) return
        ensureNotificationChannel()

        val shouldLaunchWork = synchronized(enqueueGuard) {
            if (song != null) {
                stateHolder.recordMetadata(
                    key = key,
                    songId = song.id,
                    title = song.title,
                    artist = song.artist,
                    artworkUrl = song.artworkUrl ?: song.coverArtPath,
                )
            }
            if (key in inFlightEnqueues) return
            val currentState = stateHolder.stateFor(key)
            if (currentState is DownloadState.Downloading) return

            inFlightEnqueues.add(key)
            val meta = stateHolder.metadataFor(key)
            stateHolder.setResolving(
                key = key,
                title = song?.title ?: meta?.title.orEmpty(),
                artist = song?.artist ?: meta?.artist.orEmpty(),
                songId = song?.id ?: meta?.songId.orEmpty(),
                artworkUrl = song?.let { it.artworkUrl ?: it.coverArtPath } ?: meta?.artworkUrl,
            )
            true
        }
        if (!shouldLaunchWork) return

        val meta = stateHolder.metadataFor(key)
        val inputData = Data.Builder()
            .putString(DownloadWorker.KEY_DOWNLOAD_KEY, key)
            .apply {
                (song?.id ?: meta?.songId)?.takeIf { it.isNotBlank() }?.let { putString(DownloadWorker.KEY_SONG_ID, it) }
                (song?.title ?: meta?.title)?.takeIf { it.isNotBlank() }?.let { putString(DownloadWorker.KEY_TITLE, it) }
                (song?.artist ?: meta?.artist)?.takeIf { it.isNotBlank() }?.let { putString(DownloadWorker.KEY_ARTIST, it) }
            }
            .build()

        val settings = com.gratia.music.data.SettingsDataStore(context)
        workScope.launch {
            try {
                val songDao = songDaoProvider()
                if (song != null && song.storageProvider != "local") {
                    songDao.insertSongIfAbsent(song)
                }

                val targetSongId = song?.id ?: meta?.songId
                val existingDbSong = targetSongId?.let { songDao.getSongById(it) }
                    ?: songDao.getSongById("ytm_$key")
                if (existingDbSong != null && existingDbSong.isDownloaded) {
                    if (LocalAudioAvailability.isAudioPlayableOffline(existingDbSong, context)) {
                        stateHolder.setDownloaded(key)
                        return@launch
                    } else {
                        // File disappeared externally; reset stale flag and proceed cleanly.
                        songDao.updateDownloadState(existingDbSong.id, false, null)
                    }
                }

                val workManager = WorkManager.getInstance(context)
                val existingInfos = runCatching {
                    workManager.getWorkInfosForUniqueWork(workNameFor(key)).get()
                }.getOrDefault(emptyList())
                val hasActiveWork = existingInfos.any { !it.state.isFinished }
                if (hasActiveWork) {
                    return@launch
                }

                val wifiOnly = runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(2_000L) { settings.wifiOnlyDownloadsFlow.first() }
                }.getOrNull() ?: false
                val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(
                                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                            )
                            .build()
                    )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.SECONDS)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .addTag(DOWNLOAD_WORK_TAG)
                    .addTag("$KEY_TAG_PREFIX$key")
                    .setInputData(inputData)
                    .build()

                workManager.enqueueUniqueWork(
                    workNameFor(key),
                    ExistingWorkPolicy.REPLACE,
                    request,
                ).result.get()
            } catch (e: Exception) {
                android.util.Log.e("DownloadManager", "Failed to enqueue download key=$key", e)
                stateHolder.setFailed(key, e.message ?: "Could not start download")
            } finally {
                synchronized(enqueueGuard) {
                    inFlightEnqueues.remove(key)
                }
            }
        }
    }

    /** Cancels an active/queued download, deletes its partial files, and clears its state. */
    fun cancelDownload(key: String) {
        if (key.isBlank()) return
        synchronized(enqueueGuard) { inFlightEnqueues.remove(key) }
        WorkManager.getInstance(context).cancelUniqueWork(workNameFor(key))
        stateHolder.clear(key)
        dismissNotification(key)
        workScope.launch {
            cleanupPartials(key)
        }
    }

    fun removeDownload(key: String, songId: String) {
        synchronized(enqueueGuard) { inFlightEnqueues.remove(key) }
        WorkManager.getInstance(context).cancelUniqueWork(workNameFor(key))
        stateHolder.clear(key)
        dismissNotification(key)
        workScope.launch {
            DownloadWorker.scheduleRemoval(context, songId)
            cleanupPartials(key)
        }
    }

    suspend fun reconcileDownloads() = withContext(Dispatchers.IO) {
        val workManager = WorkManager.getInstance(context)
        val activeInfos = runCatching {
            workManager.getWorkInfos(
                WorkQuery.Builder
                    .fromTags(listOf(DOWNLOAD_WORK_TAG))
                    .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED))
                    .build()
            ).get()
        }.getOrDefault(emptyList())

        val activeKeys = activeInfos
            .flatMap { it.tags }
            .filter { it.startsWith(KEY_TAG_PREFIX) }
            .map { it.removePrefix(KEY_TAG_PREFIX) }
            .toSet()

        val songDao = songDaoProvider()
        DownloadStore.reconcileWithStorage(
            context = context,
            songDao = songDao,
            stateHolder = stateHolder,
            activeWorkKeys = activeKeys,
        )

        if (activeKeys.isNotEmpty()) {
            val songsById = runCatching { songDao.getAllSongsOnce() }.getOrDefault(emptyList())
            for (key in activeKeys) {
                if (stateHolder.stateFor(key) is DownloadState.NotDownloaded) {
                    val song = songsById.firstOrNull { it.downloadKey() == key }
                    if (song != null) {
                        stateHolder.setResolving(
                            key = key,
                            title = song.title,
                            artist = song.artist,
                            songId = song.id,
                            artworkUrl = song.artworkUrl ?: song.coverArtPath,
                        )
                    }
                }
            }
        }
    }

    private fun cleanupPartials(key: String) {
        val dirs = listOf(DownloadStore.stagingDir(context), DownloadStore.internalDownloadsDir(context))
        for (dir in dirs) {
            runCatching { File(dir, "$key.part").delete() }
            runCatching { File(dir, "$key.meta").delete() }
            runCatching { File(dir, "$key.stage").delete() }
        }
    }

    val batchSummary: kotlinx.coroutines.flow.StateFlow<DownloadBatchSummary> = stateHolder.batchSummary
    val managerItems: kotlinx.coroutines.flow.StateFlow<List<DownloadItemEntry>> = stateHolder.managerItems

    /** Marks all completed and failed downloads as acknowledged so the top-bar badge hides. */
    fun acknowledgeFinishedDownloads() {
        stateHolder.acknowledgeFinished()
    }

    /** Dismisses completed and failed entries from the Download Manager sheet. */
    fun clearFinishedDownloads() {
        stateHolder.clearFinished()
    }

    /** Retries a single failed download by its stable [key]. */
    fun retryDownload(key: String) {
        if (key.isBlank()) return
        val meta = stateHolder.metadataFor(key)
        workScope.launch {
            val songDao = songDaoProvider()
            val dbSong = meta?.songId?.takeIf { it.isNotBlank() }?.let { songDao.getSongById(it) }
                ?: songDao.getSongById("ytm_$key")
            val candidate = dbSong ?: SongEntity(
                id = meta?.songId?.ifBlank { "ytm_$key" } ?: "ytm_$key",
                title = meta?.title?.ifBlank { key } ?: key,
                artist = meta?.artist.orEmpty(),
                storageProvider = "youtube_music",
                providerTrackId = key,
                artworkUrl = meta?.artworkUrl,
                coverArtPath = meta?.artworkUrl,
            )
            enqueueDownload(key, candidate)
        }
    }

    /** Retries every download currently in [DownloadState.Failed]. */
    fun retryAllFailedDownloads() {
        val failedKeys = stateHolder.states.value
            .filterValues { it is DownloadState.Failed }
            .keys
            .toList()
        for (key in failedKeys) {
            retryDownload(key)
        }
    }

    /** Cancels all active / queued downloads cleanly without leaving partial files. */
    fun cancelAllActiveDownloads() {
        val activeKeys = stateHolder.states.value
            .filterValues { it is DownloadState.Resolving || it is DownloadState.Downloading }
            .keys
            .toList()
        for (key in activeKeys) {
            cancelDownload(key)
        }
    }

    /** Live progress for [key], surfaced for progress rows. */
    fun progressFor(key: String): Flow<DownloadState> =
        stateHolder.states.map { it[key] ?: DownloadState.NotDownloaded }

    fun notificationIdFor(key: String): Int =
        NOTIFICATION_ID_BASE + (key.hashCode() and 0x0FFF_FFFF)

    private fun launchAppPendingIntent(key: String): PendingIntent? = runCatching {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        PendingIntent.getActivity(context, key.hashCode() and 0x0FFF_FFFF, intent, flags)
    }.getOrNull()

    private fun cancelPendingIntent(key: String): PendingIntent? = runCatching {
        val intent = Intent(context, DownloadCancelReceiver::class.java).apply {
            action = DownloadCancelReceiver.ACTION_CANCEL_DOWNLOAD
            putExtra(DownloadCancelReceiver.EXTRA_DOWNLOAD_KEY, key)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        PendingIntent.getBroadcast(
            context,
            (key.hashCode() and 0x0FFF_FFFF) + 10_000,
            intent,
            flags,
        )
    }.getOrNull()

    fun buildProgressNotification(
        key: String,
        title: String,
        artist: String,
        progress: Float?,
        bytesDownloaded: Long = 0L,
        totalBytes: Long? = null,
        preparing: Boolean = false,
    ): Notification {
        ensureNotificationChannel()
        val statusText = when {
            preparing -> "Preparing download…"
            progress != null && totalBytes != null && totalBytes > 0L -> {
                val pct = (progress * 100).toInt().coerceIn(0, 100)
                val doneFmt = Formatter.formatShortFileSize(context, bytesDownloaded)
                val totFmt = Formatter.formatShortFileSize(context, totalBytes)
                "Downloading · $pct% ($doneFmt / $totFmt)"
            }
            bytesDownloaded > 0L -> {
                val doneFmt = Formatter.formatShortFileSize(context, bytesDownloaded)
                "Downloading · $doneFmt"
            }
            else -> "Downloading…"
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.gratia.music.R.drawable.ic_stat_gratia)
            .setContentTitle(title.ifBlank { "Downloading track" })
            .setContentText(if (artist.isNotBlank()) "$artist · $statusText" else statusText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
        launchAppPendingIntent(key)?.let { builder.setContentIntent(it) }
        cancelPendingIntent(key)?.let { builder.addAction(0, "Cancel", it) }
        if (preparing || progress == null) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, (progress * 100).toInt().coerceIn(0, 100), false)
        }
        return builder.build()
    }

    /** Posts the per-track download notification. Truthful or indeterminate. */
    fun notifyProgress(
        key: String,
        title: String,
        artist: String,
        progress: Float?,
        bytesDownloaded: Long = 0L,
        totalBytes: Long? = null,
    ) {
        if (!canPostNotifications()) return
        val notif = buildProgressNotification(
            key = key,
            title = title,
            artist = artist,
            progress = progress,
            bytesDownloaded = bytesDownloaded,
            totalBytes = totalBytes,
            preparing = false,
        )
        NotificationManagerCompat.from(context).notify(notificationIdFor(key), notif)
    }

    fun notifyComplete(key: String, title: String, artist: String) {
        if (!canPostNotifications()) return
        ensureNotificationChannel()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.gratia.music.R.drawable.ic_stat_gratia)
            .setContentTitle(title.ifBlank { "Download complete" })
            .setContentText(if (artist.isNotBlank()) "$artist · Downloaded for offline playback" else "Downloaded for offline playback")
            .setOngoing(false)
            .setAutoCancel(true)
        launchAppPendingIntent(key)?.let { builder.setContentIntent(it) }
        NotificationManagerCompat.from(context).notify(notificationIdFor(key), builder.build())
    }

    fun notifyFailed(key: String, title: String, artist: String, message: String) {
        if (!canPostNotifications()) return
        ensureNotificationChannel()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.gratia.music.R.drawable.ic_stat_gratia)
            .setContentTitle(title.ifBlank { "Download failed" })
            .setContentText("Download failed — $message")
            .setOngoing(false)
            .setAutoCancel(true)
        launchAppPendingIntent(key)?.let { builder.setContentIntent(it) }
        NotificationManagerCompat.from(context).notify(notificationIdFor(key), builder.build())
    }

    fun dismissNotification(key: String) {
        NotificationManagerCompat.from(context).cancel(notificationIdFor(key))
    }

    companion object {
        private const val CHANNEL_ID = "gratia_downloads"
        private const val NOTIFICATION_ID_BASE = 4700
        private const val DOWNLOAD_WORK_TAG = "gratia_download"
        private const val KEY_TAG_PREFIX = "download_key_"
        fun workNameFor(key: String) = "download_$key"
    }
}
