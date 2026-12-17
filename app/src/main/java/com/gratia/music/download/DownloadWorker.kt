package com.gratia.music.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.gratia.music.GratiaApp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.LyricsRepository
import com.gratia.music.data.repository.SongRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Downloads one remote recording to app storage using [DownloadTransferEngine].
 */
class DownloadWorker(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    companion object {
        private const val TAG = "DownloadWorker"
        const val KEY_DOWNLOAD_KEY = "download_key"
        const val KEY_SONG_ID = "song_id"
        const val KEY_TITLE = "song_title"
        const val KEY_ARTIST = "song_artist"
        private const val MAX_WORK_ATTEMPTS = 3

        /**
         * Deletes the stored file for [songId] and clears its download state.
         * Runs on IO; safe to call from the UI layer via [DownloadManager].
         */
        suspend fun scheduleRemoval(context: Context, songId: String) {
            withContext(Dispatchers.IO) {
                val repo = SongRepository(GratiaApp.instance.database.songDao())
                val song = repo.getSongById(songId) ?: return@withContext
                DownloadStore.removeStoredAudio(context, song.downloadPath)
                val artwork = song.coverArtPath
                if (song.storageProvider != "local" &&
                    !com.gratia.music.artwork.LocalArtworkProvider.isProtectedCustomSource(song.coverSource) &&
                    artwork?.startsWith(context.filesDir.path) == true &&
                    repo.countSongsUsingCoverArt(artwork, songId) == 0
                ) {
                    try {
                        File(artwork).delete()
                    } catch (_: Exception) { /* artwork cleanup is best-effort */ }
                }
                repo.updateDownloadState(songId, false, null)
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val key = inputData.getString(KEY_DOWNLOAD_KEY).orEmpty()
        val title = inputData.getString(KEY_TITLE).orEmpty()
        val artist = inputData.getString(KEY_ARTIST).orEmpty()
        val manager = GratiaApp.instance.downloadManager
        val notification = manager.buildProgressNotification(
            key = key,
            title = title,
            artist = artist,
            progress = null,
            preparing = true,
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                manager.notificationIdFor(key),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(manager.notificationIdFor(key), notification)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val key = inputData.getString(KEY_DOWNLOAD_KEY)?.takeIf { it.isNotBlank() } ?: run {
            Log.e(TAG, "No download key in input data")
            return@withContext Result.failure()
        }
        val inputTitle = inputData.getString(KEY_TITLE).orEmpty()
        val inputArtist = inputData.getString(KEY_ARTIST).orEmpty()
        val inputSongId = inputData.getString(KEY_SONG_ID)

        val holder = GratiaApp.instance.downloadStateHolder
        val notifier = GratiaApp.instance.downloadManager
        val songRepo = SongRepository(GratiaApp.instance.database.songDao())

        val song: SongEntity = findSong(songRepo, key, inputSongId) ?: run {
            Log.e(TAG, "No song for download key=$key songId=$inputSongId")
            holder.setFailed(key, "Track not found")
            notifier.notifyFailed(key, inputTitle.ifBlank { "Track" }, inputArtist, "Track not found")
            return@withContext Result.failure()
        }

        holder.recordMetadata(
            key = key,
            songId = song.id,
            title = song.title,
            artist = song.artist,
            artworkUrl = song.artworkUrl ?: song.coverArtPath,
        )

        // Elevate to foreground best-effort so Android 12+ does not throttle active downloads.
        runCatching {
            val fgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(
                    notifier.notificationIdFor(key),
                    notifier.buildProgressNotification(key, song.title, song.artist, null, preparing = true),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                ForegroundInfo(
                    notifier.notificationIdFor(key),
                    notifier.buildProgressNotification(key, song.title, song.artist, null, preparing = true),
                )
            }
            setForeground(fgInfo)
        }

        try {
            Log.d(TAG, "DOWNLOAD_REQUEST key=$key attempt=$runAttemptCount title='${song.title}'")

            if (song.isDownloaded && com.gratia.music.data.local.LocalAudioAvailability.isAudioPlayableOffline(song, context)) {
                Log.d(TAG, "Already downloaded: $key")
                holder.setDownloaded(key)
                return@withContext Result.success()
            } else if (song.isDownloaded) {
                songRepo.updateDownloadState(song.id, false, null)
            }

            holder.setResolving(key, song.title, song.artist, song.id, song.artworkUrl ?: song.coverArtPath)

            val settings = com.gratia.music.data.SettingsDataStore(context)
            val qualitySetting = runCatching { settings.audioQualityFlow.first() }.getOrDefault("HIGH")
            val maxKbps = when (qualitySetting.uppercase()) {
                "LOW" -> 96
                "HIGH" -> 320
                else -> 160
            }
            Log.d(TAG, "STREAM_RESOLUTION_STARTED key=$key quality=${qualitySetting.uppercase()} ceiling=${maxKbps}kbps")

            var activeSource = GratiaApp.instance.providerManager.resolveForDownload(song, maxKbps)
            if (activeSource == null || activeSource.streamUrl.isBlank()) {
                Log.e(TAG, "STREAM_RESOLUTION_FAILED key=$key attempt=$runAttemptCount")
                return@withContext handleRetryOrFail(
                    key = key,
                    song = song,
                    message = "Couldn't prepare download",
                    holder = holder,
                    notifier = notifier,
                    permanent = false,
                )
            }

            val stagingDir = DownloadStore.stagingDir(context)
            val stagedFinalFile = File(stagingDir, "$key.stage")
            val engine = DownloadTransferEngine()

            var lastNotifiedPercent = -1
            var lastNotifiedAtMs = 0L

            val transferResult = engine.transfer(
                key = key,
                initialUrl = activeSource.streamUrl,
                downloadsDir = stagingDir,
                finalFile = stagedFinalFile,
                onProgress = { downloadedBytes, totalBytes, progress ->
                    holder.setDownloading(
                        key = key,
                        progress = progress,
                        bytesDownloaded = downloadedBytes,
                        totalBytes = totalBytes,
                        title = song.title,
                        artist = song.artist,
                    )
                    val now = System.currentTimeMillis()
                    val percent = progress?.let { (it * 100f).toInt().coerceIn(0, 100) } ?: -1
                    val shouldNotify = if (progress != null) {
                        percent != lastNotifiedPercent && (now - lastNotifiedAtMs >= 350L || percent == 100)
                    } else {
                        now - lastNotifiedAtMs >= 750L
                    }
                    if (shouldNotify) {
                        lastNotifiedPercent = percent
                        lastNotifiedAtMs = now
                        notifier.notifyProgress(
                            key = key,
                            title = song.title,
                            artist = song.artist,
                            progress = progress,
                            bytesDownloaded = downloadedBytes,
                            totalBytes = totalBytes,
                        )
                    }
                },
                onUrlExpired = {
                    GratiaApp.instance.providerManager.resolveForDownload(song, maxKbps)?.also { refreshed ->
                        activeSource = refreshed
                    }?.streamUrl
                },
            )

            when (transferResult) {
                is DownloadTransferEngine.TransferResult.PermanentFailure -> {
                    Log.e(TAG, "DOWNLOAD_PERMANENT_FAIL key=$key reason=${transferResult.message}")
                    return@withContext handleRetryOrFail(
                        key = key,
                        song = song,
                        message = transferResult.message,
                        holder = holder,
                        notifier = notifier,
                        permanent = true,
                    )
                }
                is DownloadTransferEngine.TransferResult.RetryableFailure -> {
                    Log.w(TAG, "DOWNLOAD_RETRYABLE_FAIL key=$key attempt=$runAttemptCount reason=${transferResult.message}")
                    return@withContext handleRetryOrFail(
                        key = key,
                        song = song,
                        message = transferResult.message,
                        holder = holder,
                        notifier = notifier,
                        permanent = false,
                    )
                }
                is DownloadTransferEngine.TransferResult.Success -> {
                    val ext = extFor(activeSource, transferResult.contentType)
                    val finalMime = mimeFor(ext, activeSource, transferResult.contentType)

                    // Prepare artwork & lyrics before final promotion so the exported file carries
                    // full embedded metadata, cover art, and lyrics in MediaStore on arrival.
                    val preparedMeta = prepareMetadataAndCover(
                        key = key,
                        song = song,
                        songRepo = songRepo,
                    )
                    MediaTagger.tagAudioFile(
                        file = transferResult.finalFile,
                        extension = ext,
                        metadata = preparedMeta.tagMetadata,
                    )

                    val finalized = DownloadStore.finalizeDownloadedAudio(
                        context = context,
                        song = preparedMeta.updatedSong,
                        key = key,
                        stagedFile = transferResult.finalFile,
                        extension = ext,
                        mimeType = finalMime,
                    )
                    val resolvedFormat = activeSource.format
                        ?: activeSource.mimeType?.substringAfter("audio/")?.substringBefore(';')
                        ?: transferResult.contentType?.substringAfter("audio/")?.substringBefore(';')
                        ?: ext
                    songRepo.markDownloadComplete(
                        id = song.id,
                        downloadPath = finalized.location,
                        fileSizeBytes = finalized.fileSizeBytes,
                        format = resolvedFormat,
                        bitrate = activeSource.bitrate,
                    )

                    // Mark complete cleanly once file + Room record are both committed.
                    holder.setDownloaded(key)
                    notifier.notifyComplete(key, preparedMeta.updatedSong.title, preparedMeta.updatedSong.artist)
                    Log.d(
                        TAG,
                        "DOWNLOAD_COMPLETE key=$key bytes=${finalized.fileSizeBytes} mediaStore=${finalized.exportedToMediaStore} path=${finalized.location}",
                    )
                    return@withContext Result.success()
                }
            }
        } catch (e: CancellationException) {
            Log.d(TAG, "DOWNLOAD_CANCELLED key=$key")
            holder.clear(key)
            notifier.dismissNotification(key)
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "DOWNLOAD_UNEXPECTED_ERROR key=$key attempt=$runAttemptCount", e)
            return@withContext handleRetryOrFail(
                key = key,
                song = song,
                message = e.message ?: "Download failed",
                holder = holder,
                notifier = notifier,
                permanent = false,
            )
        }
    }

    private fun handleRetryOrFail(
        key: String,
        song: SongEntity,
        message: String,
        holder: DownloadStateHolder,
        notifier: DownloadManager,
        permanent: Boolean,
    ): Result {
        if (!permanent && runAttemptCount < MAX_WORK_ATTEMPTS) {
            // WorkManager is retrying in the background with backoff: keep UI in Resolving
            // rather than falsely telling the user "Download failed".
            holder.setResolving(key, song.title, song.artist, song.id, song.artworkUrl ?: song.coverArtPath)
            notifier.notifyProgress(key, song.title, song.artist, progress = null)
            return Result.retry()
        }
        cleanupPartial(key)
        holder.setFailed(key, message)
        notifier.notifyFailed(key, song.title, song.artist, message)
        return Result.failure()
    }

    private data class PreparedDownloadMetadata(
        val updatedSong: SongEntity,
        val tagMetadata: MediaTagger.AudioTagMetadata,
    )

    private suspend fun prepareMetadataAndCover(
        key: String,
        song: SongEntity,
        songRepo: SongRepository,
    ): PreparedDownloadMetadata {
        var currentSong = song
        val coversDir = com.gratia.music.artwork.ArtworkCacheManager.coversDirectory(context)
        val existingLocalCover = com.gratia.music.artwork.LocalArtworkProvider.resolveReadableFile(currentSong.coverArtPath)
        var coverBytes: ByteArray? = runCatching {
            existingLocalCover?.readBytes()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

        val artworkCandidates = com.gratia.music.artwork.ArtworkCacheManager.archivalDownloadUrlsForSong(currentSong)
        if (artworkCandidates.isNotEmpty()) {
            try {
                val savedArt = withTimeoutOrNull(4_500L) {
                    com.gratia.music.artwork.ArtworkResolver.default.cacheManager
                        .downloadHighestCandidate(
                            coversDir = coversDir,
                            keyPrefix = "cover_$key",
                            candidateUrls = artworkCandidates,
                        )
                }
                if (savedArt != null &&
                    com.gratia.music.artwork.LocalArtworkProvider.shouldReplaceExisting(
                        existingPath = currentSong.coverArtPath,
                        existingSource = currentSong.coverSource,
                        newWidth = savedArt.width,
                        newHeight = savedArt.height,
                    )
                ) {
                    songRepo.updateCoverArt(currentSong.id, savedArt.file.absolutePath, "downloaded_artwork")
                    currentSong = currentSong.copy(
                        coverArtPath = savedArt.file.absolutePath,
                        coverSource = "downloaded_artwork",
                    )
                    coverBytes = runCatching { savedArt.file.readBytes() }.getOrNull() ?: coverBytes
                }
            } catch (e: Exception) {
                Log.w(TAG, "Artwork archival skipped for $key: ${e.message}")
            }
        }

        var plainLrc: String? = null
        var enhancedLrc: String? = null
        try {
            val lyricsEntity = withTimeoutOrNull(3_500L) {
                LyricsRepository(GratiaApp.instance.database.lyricsDao())
                    .getLyrics(currentSong, forceRefresh = false)
            }
            val rawText = lyricsEntity?.text?.takeIf { it.isNotBlank() }
            if (rawText != null) {
                when (val doc = com.gratia.music.lyrics.LyricsParser.parse(rawText)) {
                    is com.gratia.music.lyrics.LyricsDocument.WordSynced -> {
                        val plain = com.gratia.music.lyrics.runCatchingCompatToLrc(doc.lines)
                        val enh = com.gratia.music.lyrics.runCatchingCompatToEnhancedLrc(doc.lines)
                        plainLrc = plain ?: rawText
                        enhancedLrc = enh
                    }
                    is com.gratia.music.lyrics.LyricsDocument.LineSynced -> {
                        plainLrc = com.gratia.music.lyrics.runCatchingCompatToLrc(doc.lines) ?: rawText
                    }
                    is com.gratia.music.lyrics.LyricsDocument.Plain -> {
                        plainLrc = doc.text.takeIf { it.isNotBlank() }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Lyrics prefetch skipped for $key: ${e.message}")
        }

        return PreparedDownloadMetadata(
            updatedSong = currentSong,
            tagMetadata = MediaTagger.AudioTagMetadata(
                title = currentSong.title,
                artist = currentSong.artist,
                album = currentSong.album,
                genre = currentSong.genre,
                lyricsPlainLrc = plainLrc,
                lyricsEnhancedLrc = enhancedLrc,
                gratiaTrackId = currentSong.providerTrackId ?: key,
                coverArtworkBytes = coverBytes,
            ),
        )
    }

    private fun cleanupPartial(key: String) {
        val dirs = listOf(DownloadStore.stagingDir(context), DownloadStore.internalDownloadsDir(context))
        for (dir in dirs) {
            runCatching { File(dir, "$key.part").delete() }
            runCatching { File(dir, "$key.meta").delete() }
            runCatching { File(dir, "$key.stage").delete() }
        }
    }

    private suspend fun findSong(repo: SongRepository, key: String, inputSongId: String?): SongEntity? {
        if (!inputSongId.isNullOrBlank()) {
            repo.getSongById(inputSongId)?.let { return it }
        }
        return repo.getSongById("ytm_$key") ?: repo.getAllSongsOnce().firstOrNull {
            it.providerTrackId == key || it.downloadKey() == key
        }
    }

    private fun extFor(
        source: com.gratia.music.provider.PlaybackSource,
        responseContentType: String? = null,
    ): String {
        val mime = listOfNotNull(source.mimeType, responseContentType, source.format)
            .joinToString(";")
            .lowercase()
        return when {
            mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac") -> "m4a"
            mime.contains("flac") -> "flac"
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("webm") || mime.contains("opus") -> "webm"
            mime.contains("ogg") -> "ogg"
            else -> "m4a"
        }
    }

    private fun mimeFor(
        ext: String,
        source: com.gratia.music.provider.PlaybackSource,
        responseContentType: String?,
    ): String = when (ext.lowercase()) {
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "ogg" -> "audio/ogg"
        "webm" -> "audio/webm"
        else -> source.mimeType?.substringBefore(';')
            ?: responseContentType?.substringBefore(';')
            ?: "audio/mp4"
    }
}
