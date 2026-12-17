package com.gratia.music.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import com.gratia.music.data.dao.SongDao
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.hasRemoteIdentity
import java.io.File
import java.util.Locale

/**
 * Persistent storage and reconciliation helpers for downloaded tracks.
 *
 * Adapted cleanly to Android Scoped Storage (API 29+ MediaStore `IS_PENDING` for
 * `Music/Gratia` without broad storage permissions) with safe app-managed
 * fallback for WebM/Opus or API 26-28, and byte-headroom checks prior to download.
 */
object DownloadStore {

    private const val TAG = "DownloadStore"
    private const val FREE_SPACE_HEADROOM_BYTES = 8L * 1024 * 1024
    private const val UNKNOWN_LENGTH_MIN_FREE_BYTES = 16L * 1024 * 1024
    private val MEDIASTORE_AUDIO_EXTENSIONS = setOf("m4a", "mp3", "flac", "aac", "ogg")
    private val SANITIZE_REGEX = Regex("[/\\\\:*?\"<>|\\r\\n\\t\\u0000]+")

    data class FinalizedAudio(
        val location: String,
        val fileSizeBytes: Long,
        val exportedToMediaStore: Boolean,
    )

    fun stagingDir(context: Context): File =
        File(context.filesDir, "downloads/.staging").apply { mkdirs() }

    fun internalDownloadsDir(context: Context): File =
        File(context.filesDir, "downloads").apply { mkdirs() }

    fun sanitizeFilenamePart(raw: String, fallback: String): String {
        val cleaned = raw
            .replace(SANITIZE_REGEX, "_")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '_')
            .take(64)
        return cleaned.ifBlank { fallback }
    }

    fun buildDisplayFileName(song: SongEntity, key: String, extension: String): String {
        val ext = extension.lowercase(Locale.ROOT).trimStart('.').ifBlank { "m4a" }
        val artistPart = sanitizeFilenamePart(song.artist, "")
        val titlePart = sanitizeFilenamePart(song.title, key)
        val stem = if (artistPart.isNotBlank() && !artistPart.equals("Unknown Artist", ignoreCase = true)) {
            "$artistPart - $titlePart"
        } else {
            titlePart
        }
        return "${stem.take(110)}.$ext"
    }

    fun hasEnoughFreeSpace(directory: File, expectedBytes: Long?): Boolean {
        val available = availableBytesFor(directory)
        return hasEnoughFreeSpace(available, expectedBytes)
    }

    fun hasEnoughFreeSpace(availableBytes: Long, expectedBytes: Long?): Boolean {
        if (availableBytes <= 0L) return false
        val required = if (expectedBytes != null && expectedBytes > 0L) {
            expectedBytes + FREE_SPACE_HEADROOM_BYTES
        } else {
            UNKNOWN_LENGTH_MIN_FREE_BYTES
        }
        return availableBytes >= required
    }

    fun availableBytesFor(directory: File): Long {
        directory.mkdirs()
        return runCatching {
            StatFs(directory.absolutePath).availableBytes
        }.getOrElse {
            directory.usableSpace
        }
    }

    /**
     * Atomically promotes [stagedFile] to its final storage location:
     * - API 29+ with standard MediaStore containers (`m4a`/`mp3`/`flac`): `MediaStore.Audio.Media`
     *   under `Music/Gratia` with `IS_PENDING` protection and no storage permission needed.
     * - Other containers (`webm`) or API 26-28 or MediaStore fallback: `files/downloads/$key.$ext`.
     */
    fun finalizeDownloadedAudio(
        context: Context,
        song: SongEntity,
        key: String,
        stagedFile: File,
        extension: String,
        mimeType: String,
    ): FinalizedAudio {
        val ext = extension.lowercase(Locale.ROOT).trimStart('.').ifBlank { "m4a" }
        val byteCount = stagedFile.length()
        require(stagedFile.exists() && byteCount > 0L) { "Staged audio file missing or empty" }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ext in MEDIASTORE_AUDIO_EXTENSIONS) {
            exportToMediaStore(context, song, key, stagedFile, ext, mimeType, byteCount)?.let { uriString ->
                runCatching { stagedFile.delete() }
                // Clean up any older internal copy for the same track so disk space is not duplicated.
                runCatching { File(internalDownloadsDir(context), "$key.$ext").delete() }
                return FinalizedAudio(
                    location = uriString,
                    fileSizeBytes = byteCount,
                    exportedToMediaStore = true,
                )
            }
        }

        val finalInternal = File(internalDownloadsDir(context), "$key.$ext")
        if (finalInternal.exists()) finalInternal.delete()
        val moved = stagedFile.renameTo(finalInternal) || runCatching {
            stagedFile.copyTo(finalInternal, overwrite = true)
            stagedFile.delete()
            true
        }.getOrDefault(false)
        check(moved && finalInternal.exists() && finalInternal.length() > 0L) {
            "Could not finalize internal download file"
        }
        return FinalizedAudio(
            location = finalInternal.absolutePath,
            fileSizeBytes = finalInternal.length(),
            exportedToMediaStore = false,
        )
    }

    private fun exportToMediaStore(
        context: Context,
        song: SongEntity,
        key: String,
        stagedFile: File,
        extension: String,
        mimeType: String,
        byteCount: Long,
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val displayName = buildDisplayFileName(song, key, extension)
        val artistClean = song.artist.trim().takeUnless {
            com.gratia.music.utils.ArtistParser.isUnknownArtistName(it)
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.TITLE, song.title.ifBlank { displayName.substringBeforeLast('.') })
            if (!artistClean.isNullOrBlank()) put(MediaStore.Audio.Media.ARTIST, artistClean)
            if (!song.album.isNullOrBlank()) put(MediaStore.Audio.Media.ALBUM, song.album)
            if (song.durationMs > 0L) put(MediaStore.Audio.Media.DURATION, song.durationMs)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Gratia")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val itemUri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
            val out = resolver.openOutputStream(itemUri, "w") ?: error("MediaStore output stream unavailable")
            out.use { output ->
                stagedFile.inputStream().buffered(64 * 1024).use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
                output.flush()
            }
            val commit = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, commit, null, null)
            Log.d(TAG, "MEDIASTORE_COMMITTED uri=$itemUri bytes=$byteCount")
            itemUri.toString()
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore export failed, falling back to internal storage: ${e.message}")
            runCatching { resolver.delete(itemUri, null, null) }
            null
        }
    }

    fun removeStoredAudio(context: Context, pathOrUri: String?) {
        if (pathOrUri.isNullOrBlank()) return
        when {
            pathOrUri.startsWith("content://", ignoreCase = true) -> {
                runCatching {
                    context.contentResolver.delete(Uri.parse(pathOrUri), null, null)
                }.onFailure {
                    Log.w(TAG, "Could not delete content URI $pathOrUri: ${it.message}")
                }
            }
            pathOrUri.startsWith("file://", ignoreCase = true) -> {
                runCatching {
                    Uri.parse(pathOrUri).path?.let { File(it).delete() }
                }
            }
            else -> {
                runCatching { File(pathOrUri).delete() }
                    .onFailure { Log.w(TAG, "Could not delete file $pathOrUri: ${it.message}") }
            }
        }
    }

    fun querySizeBytes(context: Context, song: SongEntity): Long {
        song.fileSizeBytes?.takeIf { it > 0L }?.let { return it }
        val path = song.downloadPath ?: return 0L
        return when {
            path.startsWith("content://", ignoreCase = true) -> runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")?.use { afd ->
                    afd.length.takeIf { it > 0L } ?: 0L
                } ?: 0L
            }.getOrDefault(0L)
            path.startsWith("file://", ignoreCase = true) -> runCatching {
                Uri.parse(path).path?.let { File(it).length().takeIf { len -> len > 0L } } ?: 0L
            }.getOrDefault(0L)
            else -> runCatching { File(path).length().takeIf { it > 0L } ?: 0L }.getOrDefault(0L)
        }
    }

    /**
     * Reconciles Room `isDownloaded` flags against actual readable files/URIs on disk,
     * repairs missing entries, and seeds [DownloadStateHolder] with verified downloads.
     */
    suspend fun reconcileWithStorage(
        context: Context,
        songDao: SongDao,
        stateHolder: DownloadStateHolder,
        activeWorkKeys: Set<String> = emptySet(),
    ) {
        val flaggedDownloaded = songDao.getDownloadedSongsOnce()
        for (song in flaggedDownloaded) {
            val playable = LocalAudioAvailability.isAudioPlayableOffline(song, context)
            val hasRemoteKey = song.hasRemoteIdentity()
            if (playable) {
                if (hasRemoteKey) {
                    val key = song.downloadKey()
                    stateHolder.recordMetadata(
                        key = key,
                        songId = song.id,
                        title = song.title,
                        artist = song.artist,
                        artworkUrl = song.artworkUrl ?: song.coverArtPath,
                        acknowledged = true,
                    )
                    stateHolder.setDownloaded(key, markUnacknowledged = false)
                }
            } else {
                Log.w(TAG, "RECONCILE_MISSING_FILE id=${song.id} path=${song.downloadPath}")
                songDao.updateDownloadState(song.id, false, null)
                if (hasRemoteKey) {
                    stateHolder.clear(song.downloadKey())
                }
            }
        }

        // Remove stale temp partials that belong to finished or unscheduled tracks.
        val now = System.currentTimeMillis()
        val maxOrphanAgeMs = 24L * 60 * 60 * 1000
        val dirs = listOf(stagingDir(context), internalDownloadsDir(context))
        for (dir in dirs) {
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                val isPartial = name.endsWith(".part") || name.endsWith(".meta") || name.endsWith(".stage")
                if (!isPartial) return@forEach
                val stem = name.substringBeforeLast('.')
                if (stem !in activeWorkKeys && now - file.lastModified() > maxOrphanAgeMs) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}
