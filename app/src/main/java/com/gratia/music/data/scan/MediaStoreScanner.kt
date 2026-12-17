package com.gratia.music.data.scan

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.gratia.music.data.CoverArtManager
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.SongRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.ExistingWorkPolicy

object MediaStoreScanner {

    private const val TAG = "MediaStoreScanner"

    suspend fun scanLocalMusic(context: Context, songRepository: SongRepository): Int = withContext(Dispatchers.IO) {
        var importedCount = 0
        val contentResolver = context.contentResolver

        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val baseProjection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            baseProjection.add(MediaStore.Audio.Media.GENRE)
        }
        val projection = baseProjection.toTypedArray()

        // Filter: is_music = 1 and duration >= 15 seconds (filtering short files similar to Retro/general player preferences)
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 15000"

        val cursor = try {
            contentResolver.query(
                uri,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query MediaStore", e)
            null
        }

        cursor?.use { cur ->
            val idCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val dataCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val mimeCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val sizeCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val modifiedCol = cur.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                cur.getColumnIndex(MediaStore.Audio.Media.GENRE)
            } else -1

            while (cur.moveToNext()) {
                val mediaId = cur.getLong(idCol)
                val filePath = cur.getString(dataCol) ?: continue

                // Skip app-internal cache / download staging files
                if (isAppPrivatePath(context, filePath)) continue

                // Check if file physically exists
                val file = File(filePath)
                if (!file.exists()) continue

                // Construct standard media content URI
                val songLocalUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    mediaId
                ).toString()

                // Derive fallback deterministic local UUID only if not already tracked in Room
                val songId = UUID.nameUUIDFromBytes(filePath.toByteArray()).toString()
                val embeddedTrackId = com.gratia.music.download.MediaTagger.readEmbeddedTrackId(file)

                val rawMediaStoreGenre = if (genreCol >= 0) cur.getString(genreCol) else null
                val resolvedGenre by lazy {
                    com.gratia.music.data.metadata.GenreNormalizer.normalizeStoredTag(rawMediaStoreGenre)
                        ?: com.gratia.music.data.metadata.GenreNormalizer.extractGenreFromAudio(
                            context = context,
                            uri = Uri.parse(songLocalUri),
                            filePath = filePath,
                        )
                }

                // Reconcile against existing downloaded or local tracks before creating a new UUID row.
                val existing = findExistingSong(
                    songRepository = songRepository,
                    songId = songId,
                    songLocalUri = songLocalUri,
                    filePath = filePath,
                    embeddedTrackId = embeddedTrackId,
                )
                if (existing != null) {
                    val missingCover = !hasReadableLocalCover(existing.coverArtPath)
                    val extractedCover = if (missingCover) {
                        extractAndSaveCover(context, existing.id, Uri.parse(songLocalUri))
                    } else null
                    val reconciled = mergeExistingSongWithMediaStore(
                        existing = existing,
                        songLocalUri = songLocalUri,
                        filePath = filePath,
                        mediaDurationMs = cur.getLong(durationCol),
                        mediaSizeBytes = cur.getLong(sizeCol),
                        backfilledGenre = if (existing.genre.isNullOrBlank()) resolvedGenre else null,
                        extractedCoverPath = extractedCover,
                    )
                    if (reconciled != existing) {
                        songRepository.updateSong(reconciled)
                    }
                    continue
                }

                val rawTitle = cur.getString(titleCol)?.trim()
                val title = normalizeScannedTitle(rawTitle, file, filePath, embeddedTrackId)
                val rawArtist = cur.getString(artistCol)?.trim()
                val artist = normalizeScannedArtist(rawArtist)
                val album = cur.getString(albumCol)?.trim()?.takeUnless {
                    com.gratia.music.utils.ArtistParser.isUnknownArtistName(it)
                }
                val duration = cur.getLong(durationCol)
                val mimeType = cur.getString(mimeCol)
                val size = cur.getLong(sizeCol)
                val modifiedTime = cur.getLong(modifiedCol) * 1000L

                val persistentId = if (!embeddedTrackId.isNullOrBlank()) "ytm_$embeddedTrackId" else songId
                val coverArtPath = extractAndSaveCover(context, persistentId, Uri.parse(songLocalUri))
                val coverSource = if (coverArtPath != null) "embedded" else null

                val newSong = if (!embeddedTrackId.isNullOrBlank() && isGratiaDownloadPath(filePath)) {
                    SongEntity(
                        id = "ytm_$embeddedTrackId",
                        title = title,
                        artist = artist,
                        album = album,
                        genre = resolvedGenre,
                        durationMs = duration,
                        localUri = songLocalUri,
                        storagePath = filePath,
                        storageProvider = "youtube_music",
                        providerTrackId = embeddedTrackId,
                        isDownloaded = true,
                        downloadPath = songLocalUri,
                        mimeType = mimeType,
                        fileSizeBytes = size,
                        fileName = file.name,
                        createdAt = modifiedTime,
                        updatedAt = System.currentTimeMillis(),
                        coverArtPath = coverArtPath,
                        coverSource = coverSource,
                    )
                } else {
                    SongEntity(
                        id = songId,
                        title = title,
                        artist = artist,
                        album = album,
                        genre = resolvedGenre,
                        durationMs = duration,
                        localUri = songLocalUri,
                        storagePath = filePath,
                        mimeType = mimeType,
                        fileSizeBytes = size,
                        fileName = file.name,
                        createdAt = modifiedTime,
                        updatedAt = System.currentTimeMillis(),
                        coverArtPath = coverArtPath,
                        coverSource = coverSource,
                    )
                }

                songRepository.insertSong(newSong)
                importedCount++
            }
        }

        // Trigger background sync for missing cover art from Deezer
        val syncRequest = OneTimeWorkRequestBuilder<CoverArtSyncWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "CoverArtSync",
            ExistingWorkPolicy.REPLACE,
            syncRequest
        )

        val orphanedCount = songRepository.removeOrphanedSongs()
        if (orphanedCount > 0) {
            Log.d(TAG, "Removed $orphanedCount orphaned songs from the repository")
            // PlayerManager queue update is handled reactively by the UI observing the queue, 
            // but we might want to also remove from PlayerManager if it was playing.
            // Since this runs in background, the flow will update naturally.
        }

        importedCount
    }

    internal suspend fun findExistingSong(
        songRepository: SongRepository,
        songId: String,
        songLocalUri: String,
        filePath: String,
        embeddedTrackId: String?,
    ): SongEntity? {
        return songRepository.getSongByDownloadPath(songLocalUri)
            ?: songRepository.getSongByDownloadPath(filePath)
            ?: songRepository.getSongByStoragePath(filePath)
            ?: songRepository.getSongByLocalUri(songLocalUri)
            ?: embeddedTrackId?.takeIf { it.isNotBlank() }?.let { tid ->
                songRepository.getSongById("ytm_$tid")
            }
            ?: songRepository.getSongById(songId)
    }

    internal fun mergeExistingSongWithMediaStore(
        existing: SongEntity,
        songLocalUri: String,
        filePath: String,
        mediaDurationMs: Long,
        mediaSizeBytes: Long,
        backfilledGenre: String?,
        extractedCoverPath: String?,
    ): SongEntity {
        val nextLocalUri = if (existing.isDownloaded && existing.storageProvider != "local") {
            existing.localUri ?: songLocalUri
        } else {
            songLocalUri
        }
        val nextStoragePath = existing.storagePath?.takeIf { it.isNotBlank() } ?: filePath
        val nextDuration = if (existing.durationMs > 0L) existing.durationMs else mediaDurationMs.coerceAtLeast(0L)
        val nextSize = existing.fileSizeBytes?.takeIf { it > 0L } ?: mediaSizeBytes.takeIf { it > 0L }
        val nextGenre = existing.genre?.takeIf { it.isNotBlank() } ?: backfilledGenre?.takeIf { it.isNotBlank() }
        val shouldKeepExistingCover = hasReadableLocalCover(existing.coverArtPath) ||
            com.gratia.music.artwork.LocalArtworkProvider.isProtectedCustomSource(existing.coverSource) ||
            (existing.coverArtPath?.startsWith("http", ignoreCase = true) == true)
        val nextCover = if (shouldKeepExistingCover) existing.coverArtPath else (extractedCoverPath ?: existing.coverArtPath)
        val nextCoverSource = if (shouldKeepExistingCover || extractedCoverPath == null) existing.coverSource else "embedded"

        if (nextLocalUri == existing.localUri &&
            nextStoragePath == existing.storagePath &&
            nextDuration == existing.durationMs &&
            nextSize == existing.fileSizeBytes &&
            nextGenre == existing.genre &&
            nextCover == existing.coverArtPath &&
            nextCoverSource == existing.coverSource
        ) {
            return existing
        }

        return existing.copy(
            localUri = nextLocalUri,
            storagePath = nextStoragePath,
            durationMs = nextDuration,
            fileSizeBytes = nextSize,
            genre = nextGenre,
            coverArtPath = nextCover,
            coverSource = nextCoverSource,
            updatedAt = System.currentTimeMillis(),
        )
    }

    internal fun normalizeScannedArtist(rawArtist: String?): String {
        val trimmed = rawArtist?.trim().orEmpty()
        if (com.gratia.music.utils.ArtistParser.isUnknownArtistName(trimmed)) {
            return "Unknown Artist"
        }
        return trimmed
    }

    internal fun normalizeScannedTitle(
        rawTitle: String?,
        file: File,
        filePath: String,
        embeddedTrackId: String?,
    ): String {
        val candidate = rawTitle?.trim().takeIf { !it.isNullOrBlank() } ?: file.nameWithoutExtension
        // Strip legacy Gratia suffix "(<8-char key>)" if present on older files in /Music/Gratia
        if (!embeddedTrackId.isNullOrBlank() || isGratiaDownloadPath(filePath)) {
            val cleaned = candidate.replace(Regex("""\s*\([A-Za-z0-9_-]{8}\)$"""), "").trim()
            if (cleaned.isNotBlank()) return cleaned
        }
        return candidate.ifBlank { "Unknown Title" }
    }

    internal fun isGratiaDownloadPath(filePath: String): Boolean =
        filePath.replace('\\', '/').contains("/Gratia/", ignoreCase = true)

    internal fun isAppPrivatePath(context: Context, filePath: String): Boolean {
        val normalized = filePath.replace('\\', '/')
        val filesRoot = context.filesDir.absolutePath.replace('\\', '/')
        val cacheRoot = context.cacheDir.absolutePath.replace('\\', '/')
        return normalized.startsWith(filesRoot) || normalized.startsWith(cacheRoot)
    }

    private fun hasReadableLocalCover(coverArtPath: String?): Boolean {
        if (coverArtPath.isNullOrBlank()) return false
        return com.gratia.music.artwork.LocalArtworkProvider.resolveReadableFile(coverArtPath) != null
    }

    private fun extractAndSaveCover(context: Context, songId: String, songUri: Uri): String? {
        return try {
            val embeddedBytes = CoverArtManager.extractEmbeddedCoverBytes(context, songUri)
            if (embeddedBytes != null && embeddedBytes.isNotEmpty()) {
                CoverArtManager.saveRawCoverBytes(context, songId, embeddedBytes)
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract cover art for $songId: ${e.message}")
            null
        }
    }
}
