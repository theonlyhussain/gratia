package com.gratia.music.data.repository

import android.content.Context
import android.net.Uri
import com.gratia.music.GratiaApp
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.dao.ArtistDao
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.ArtistEntity
import com.gratia.music.data.network.ArtistImageFetcher
import com.gratia.music.data.network.NetworkMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure retry & safe-merge policy for [ArtistRepository].
 *
 * Ensures existing rows that previously failed to obtain an image (`pictureUrl == null`)
 * are automatically retried once connectivity / online data allows, without ever
 * overwriting user-chosen `localPicturePath` artwork or spamming APIs within cooldown.
 */
object ArtistImageRetryPolicy {
    const val RETRY_COOLDOWN_MS: Long = 5L * 60L * 1000L

    fun shouldFetchArtistPicture(
        existing: ArtistEntity?,
        isRemoteAllowed: Boolean,
        lastAttemptMs: Long?,
        nowMs: Long,
        cooldownMs: Long = RETRY_COOLDOWN_MS,
        hasValidLocalPath: Boolean = !existing?.localPicturePath.isNullOrBlank(),
    ): Boolean {
        if (!isRemoteAllowed) return false
        if (existing != null) {
            if (hasValidLocalPath) return false
            if (!existing.pictureUrl.isNullOrBlank()) return false
        }
        if (lastAttemptMs != null && nowMs - lastAttemptMs in 0 until cooldownMs) return false
        return true
    }

    /**
     * Validates that a stored `localPicturePath` still points to a readable file or content URI.
     * Prevents expired `GetContent()` URIs from blocking remote artist image resolution forever.
     */
    fun isLocalPictureReadable(context: Context?, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val trimmed = path.trim()
        if (trimmed.startsWith("content://", ignoreCase = true)) {
            val ctx = context ?: return false
            return runCatching {
                ctx.contentResolver.openAssetFileDescriptor(Uri.parse(trimmed), "r")?.use { true } == true
            }.getOrDefault(false)
        }
        val file = if (trimmed.startsWith("file://", ignoreCase = true)) {
            File(Uri.parse(trimmed).path ?: return false)
        } else {
            File(trimmed)
        }
        return file.exists() && file.isFile && file.length() > 0L
    }

    /**
     * Merges [fetchedUrl] into [existing] while strictly preserving `localPicturePath`.
     * Returns null when there is nothing meaningful to write.
     */
    fun mergeFetchedPictureUrl(
        existing: ArtistEntity,
        fetchedUrl: String?,
        nowMs: Long,
    ): ArtistEntity? {
        if (fetchedUrl.isNullOrBlank()) return null
        if (existing.pictureUrl == fetchedUrl) return null
        return existing.copy(
            pictureUrl = fetchedUrl,
            updatedAt = nowMs,
        )
    }
}

class ArtistRepository(private val artistDao: ArtistDao) {

    companion object {
        private val recentAttemptTimestamps = ConcurrentHashMap<String, Long>()
    }

    /**
     * Gets an ArtistEntity as a Flow, acting as the single source of truth.
     * Creates a row if missing AND safely retries missing `pictureUrl` entries when online,
     * while strictly preserving custom `localPicturePath` images.
     */
    fun getArtistFlow(name: String): Flow<ArtistEntity?> = flow {
        if (name.isBlank() || name == "<unknown>") {
            emit(null)
            return@flow
        }

        var artist = artistDao.getArtistByName(name)
        if (artist == null) {
            artist = ArtistEntity(name = name)
            artistDao.insertArtist(artist)
        }

        val appCtx = runCatching { GratiaApp.instance.applicationContext }.getOrNull()
        val hasValidLocal = ArtistImageRetryPolicy.isLocalPictureReadable(appCtx, artist.localPicturePath)
        if (!artist.localPicturePath.isNullOrBlank() && !hasValidLocal) {
            // Clear stale/expired local URI so missing custom files never trap UI or retry logic.
            val cleared = artist.copy(localPicturePath = null, updatedAt = System.currentTimeMillis())
            artistDao.updateArtist(cleared)
            artist = cleared
        }

        val nowMs = System.currentTimeMillis()
        val key = name.trim().lowercase()
        val isRemoteAllowed = checkRemoteAllowed()
        if (ArtistImageRetryPolicy.shouldFetchArtistPicture(
                existing = artist,
                isRemoteAllowed = isRemoteAllowed,
                lastAttemptMs = recentAttemptTimestamps[key],
                nowMs = nowMs,
                hasValidLocalPath = hasValidLocal,
            )
        ) {
            recentAttemptTimestamps[key] = nowMs
            val fetchedUrl = ArtistImageFetcher.getArtistPictureUrl(name)
            val latest = artistDao.getArtistByName(name)
            if (latest != null) {
                ArtistImageRetryPolicy.mergeFetchedPictureUrl(latest, fetchedUrl, System.currentTimeMillis())
                    ?.let { artistDao.updateArtist(it) }
            }
        }

        emitAll(artistDao.getArtistByNameFlow(name))
    }.flowOn(Dispatchers.IO)

    /**
     * Copies a user-picked custom photo into app-managed storage (`filesDir/artist_covers`)
     * so permission revocation after app restarts never loses custom artwork.
     */
    suspend fun saveCustomImageFromUri(context: Context, name: String, sourceUri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "artist_covers").apply { mkdirs() }
            val safeName = name.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "_").ifBlank { "artist" }
            val destFile = File(dir, "${safeName}_${System.currentTimeMillis()}.jpg")
            val copied = runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
                destFile.exists() && destFile.length() > 0L
            }.getOrDefault(false)
            if (!copied) {
                runCatching { destFile.delete() }
                return@withContext false
            }
            val existing = artistDao.getArtistByName(name)
            val oldPath = existing?.localPicturePath
            updateCustomImage(name, destFile.absolutePath)
            deleteManagedCoverIfDifferent(context, oldPath, destFile.absolutePath)
            true
        }

    private fun deleteManagedCoverIfDifferent(context: Context, oldPath: String?, keepPath: String?) {
        if (oldPath.isNullOrBlank() || oldPath == keepPath) return
        val managedRoot = runCatching { File(context.filesDir, "artist_covers").canonicalPath }.getOrNull() ?: return
        runCatching {
            val f = File(oldPath)
            if (f.canonicalPath.startsWith(managedRoot) && f.exists()) {
                f.delete()
            }
        }
    }

    /**
     * Set a user-selected custom image for the given artist name.
     */
    suspend fun updateCustomImage(name: String, localPath: String?) {
        withContext(Dispatchers.IO) {
            val artist = artistDao.getArtistByName(name)
            if (artist != null) {
                artistDao.updateArtist(artist.copy(localPicturePath = localPath, updatedAt = System.currentTimeMillis()))
            } else {
                artistDao.insertArtist(ArtistEntity(name = name, localPicturePath = localPath))
            }
        }
    }

    /**
     * Clears the custom image and re-fetches the default API image for the artist.
     */
    suspend fun resetToDefaultImage(name: String) {
        withContext(Dispatchers.IO) {
            val artist = artistDao.getArtistByName(name)
            val fetchedUrl = if (checkRemoteAllowed()) ArtistImageFetcher.getArtistPictureUrl(name) else null

            if (artist != null) {
                val appCtx = runCatching { GratiaApp.instance.applicationContext }.getOrNull()
                val oldLocalPath = artist.localPicturePath
                val updated = artist.copy(
                    localPicturePath = null,
                    pictureUrl = fetchedUrl ?: artist.pictureUrl,
                    updatedAt = System.currentTimeMillis(),
                )
                artistDao.updateArtist(updated)
                if (appCtx != null) {
                    deleteManagedCoverIfDifferent(appCtx, oldLocalPath, keepPath = null)
                }
            } else {
                artistDao.insertArtist(ArtistEntity(name = name, pictureUrl = fetchedUrl))
            }
        }
    }

    private suspend fun checkRemoteAllowed(): Boolean {
        val online = NetworkMonitor.isOnline.value
        val onlineEnabled = runCatching {
            val appCtx = GratiaApp.instance.applicationContext
            SettingsDataStore(appCtx).onlineDataEnabledFlow.first()
        }.getOrDefault(true)
        return LocalAudioAvailability.isRemoteNetworkAllowed(online, onlineEnabled)
    }
}
