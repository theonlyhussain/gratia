package com.gratia.music.data.metadata

import android.content.Context
import android.util.Log
import com.gratia.music.data.dao.ArtworkDao
import com.gratia.music.data.model.ArtworkEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ArtworkManager(
    private val context: Context,
    private val artworkDao: ArtworkDao
) {
    private val TAG = "ArtworkManager"

    private fun cacheDir(): File = File(context.filesDir, "artwork_cache").apply {
        if (!exists()) mkdirs()
    }

    private fun deterministicKey(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Retrieves local artwork if cached, otherwise downloads, caches persistently under
     * `filesDir/artwork_cache` with a deterministic key, and returns the local path.
     */
    suspend fun getOrDownloadArtwork(url: String): String? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null

        val existing = artworkDao.getArtworkByUrl(url)
        if (existing != null && File(existing.localPath).let { it.isFile && it.length() > 0L }) {
            return@withContext existing.localPath
        }

        val targetFile = File(cacheDir(), "${deterministicKey(url)}.jpg")
        if (targetFile.isFile && targetFile.length() > 0L) {
            val hash = calculateHash(targetFile.absolutePath)
            artworkDao.insertArtwork(ArtworkEntity(url = url, localPath = targetFile.absolutePath, hash = hash))
            return@withContext targetFile.absolutePath
        }

        val localPath = downloadImage(url, targetFile) ?: return@withContext null
        val hash = calculateHash(localPath)

        val entity = ArtworkEntity(
            url = url,
            localPath = localPath,
            hash = hash
        )
        artworkDao.insertArtwork(entity)
        return@withContext localPath
    }

    private fun downloadImage(urlString: String, targetFile: File): String? {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        var connection: HttpURLConnection? = null
        try {
            val url = URL(urlString)
            connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) {
                return null
            }

            connection.inputStream.use { inputStream ->
                FileOutputStream(tempFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            if (!tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return null
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            return targetFile.absolutePath
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            Log.e(TAG, "Failed to download artwork: $urlString", e)
            return null
        } finally {
            connection?.disconnect()
        }
    }

    private fun calculateHash(filePath: String): String {
        val file = File(filePath)
        if (!file.exists()) return ""
        val bytes = file.readBytes()
        val md = MessageDigest.getInstance("MD5")
        val hashBytes = md.digest(bytes)
        return hashBytes.joinToString("") { "%02x".format(it) }
    }
}
