package com.gratia.music.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class CacheManager(private val context: Context) {

    suspend fun getArtworkCacheSize(): Long = withContext(Dispatchers.IO) {
        getFolderSize(File(context.filesDir, "artwork_cache"))
    }

    suspend fun getCoilCacheSize(): Long = withContext(Dispatchers.IO) {
        getFolderSize(File(context.cacheDir, "artwork_disk_cache")) +
            getFolderSize(File(context.cacheDir, "image_cache"))
    }

    suspend fun clearArtworkCache() = withContext(Dispatchers.IO) {
        deleteFolder(File(context.filesDir, "artwork_cache"))
        // Delete database entries too?
        com.gratia.music.GratiaApp.instance.database.artworkDao().clearCache()
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    suspend fun clearCoilCache() = withContext(Dispatchers.IO) {
        runCatching {
            val loader = coil.Coil.imageLoader(context)
            loader.diskCache?.clear()
            loader.memoryCache?.clear()
        }
        deleteFolder(File(context.cacheDir, "artwork_disk_cache"))
        deleteFolder(File(context.cacheDir, "image_cache"))
        CoverColorCache.clearCache()
    }

    suspend fun getPlaybackAudioCacheSize(): Long = withContext(Dispatchers.IO) {
        getFolderSize(File(context.cacheDir, "audio_cache"))
    }

    suspend fun clearPlaybackAudioCache(): Int = withContext(Dispatchers.IO) {
        com.gratia.music.player.PlaybackAudioCache.getInstance(context).clearPlaybackCache()
    }

    suspend fun clearAllCaches() {
        clearArtworkCache()
        clearCoilCache()
        clearPlaybackAudioCache()
    }

    private fun getFolderSize(folder: File): Long {
        var size: Long = 0
        if (folder.exists() && folder.isDirectory) {
            folder.listFiles()?.forEach { file ->
                size += if (file.isDirectory) getFolderSize(file) else file.length()
            }
        }
        return size
    }

    private fun deleteFolder(folder: File) {
        if (folder.exists() && folder.isDirectory) {
            folder.listFiles()?.forEach { file ->
                if (file.isDirectory) deleteFolder(file) else file.delete()
            }
        }
    }
}
