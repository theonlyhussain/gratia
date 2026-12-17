package com.gratia.music.data.local

import android.content.Context
import android.net.Uri
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.isLocalTrack
import com.gratia.music.data.model.playsFromDevice
import java.io.File

/**
 * Shared connectivity and offline-playability checks.
 *
 * Offline state is an AND gate in the positive direction: remote requests and
 * uncached remote shelves are allowed ONLY when the device has validated network
 * connectivity AND the user's `onlineDataEnabled` setting is true. Conversely, a
 * track is playable offline ONLY when real, readable, non-empty audio bytes
 * exist on-device (never because artwork, lyrics, or playback history were cached).
 */
object LocalAudioAvailability {

    /** True only when remote network requests and remote browse shelves are permitted. */
    fun isRemoteNetworkAllowed(isOnline: Boolean, onlineDataEnabled: Boolean): Boolean =
        isOnline && onlineDataEnabled

    /** True when the app must operate strictly offline. */
    fun isEffectiveOffline(isOnline: Boolean, onlineDataEnabled: Boolean): Boolean =
        !isRemoteNetworkAllowed(isOnline = isOnline, onlineDataEnabled = onlineDataEnabled)

    /**
     * Checks whether [song] has verifiable local audio bytes on this device.
     */
    fun isAudioPlayableOffline(song: SongEntity, context: Context): Boolean {
        return isAudioPlayableOffline(
            song = song,
            fileReadableAndNonEmpty = ::isFileReadableAndNonEmpty,
            uriReadable = { uriString -> isUriReadable(context, uriString) }
        )
    }

    /**
     * Pure testable overload using injected file/URI probes.
     */
    fun isAudioPlayableOffline(
        song: SongEntity,
        fileReadableAndNonEmpty: (String) -> Boolean,
        uriReadable: (String) -> Boolean
    ): Boolean {
        // Stream-only tracks without a download are never offline playable,
        // even if lyrics or artwork are cached locally.
        if (!song.playsFromDevice()) return false

        // Prefer verifying downloaded file when flagged as downloaded.
        if (song.isDownloaded) {
            val downloadPath = song.downloadPath
            if (!downloadPath.isNullOrBlank()) {
                if (isPathOrUriReadable(downloadPath, fileReadableAndNonEmpty, uriReadable)) {
                    return true
                }
            }
            // If it is not also a local MediaStore track, a missing download file means unplayable.
            if (!song.isLocalTrack()) return false
        }

        // Local track: require a real readable storagePath or localUri.
        if (song.isLocalTrack()) {
            val storagePath = song.storagePath
            if (!storagePath.isNullOrBlank() && fileReadableAndNonEmpty(storagePath)) {
                return true
            }
            val localUri = song.localUri
            if (!localUri.isNullOrBlank() && isPathOrUriReadable(localUri, fileReadableAndNonEmpty, uriReadable)) {
                return true
            }
        }

        return false
    }

    fun isDownloadLocationReadable(context: Context, pathOrUri: String?): Boolean {
        if (pathOrUri.isNullOrBlank()) return false
        return isPathOrUriReadable(
            pathOrUri = pathOrUri,
            fileReadableAndNonEmpty = ::isFileReadableAndNonEmpty,
            uriReadable = { uri -> isUriReadable(context, uri) },
        )
    }

    private fun isPathOrUriReadable(
        pathOrUri: String,
        fileReadableAndNonEmpty: (String) -> Boolean,
        uriReadable: (String) -> Boolean
    ): Boolean {
        return when {
            pathOrUri.startsWith("content://", ignoreCase = true) -> uriReadable(pathOrUri)
            pathOrUri.startsWith("file://", ignoreCase = true) -> {
                val parsedPath = runCatching { Uri.parse(pathOrUri).path }.getOrNull()
                !parsedPath.isNullOrBlank() && fileReadableAndNonEmpty(parsedPath)
            }
            else -> fileReadableAndNonEmpty(pathOrUri)
        }
    }

    fun isFileReadableAndNonEmpty(path: String): Boolean {
        val file = File(path)
        return file.exists() && file.isFile && file.canRead() && file.length() > 0L
    }

    private fun isUriReadable(context: Context, uriString: String): Boolean {
        return try {
            val uri = Uri.parse(uriString)
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                // UNKNOWN_LENGTH (-1) is valid for some providers when streamable,
                // while 0 means an empty/placeholder file.
                afd.length != 0L
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Counts non-empty cached audio files under `cacheDir/audio_cache` and returns (count, bytes).
     */
    fun getCachedAudioStats(cacheDir: File): Pair<Int, Long> {
        val audioDir = File(cacheDir, "audio_cache")
        if (!audioDir.exists() || !audioDir.isDirectory) return 0 to 0L
        val files = audioDir.listFiles()?.filter { it.isFile && it.length() > 0L } ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }
}
