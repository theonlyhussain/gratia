package com.gratia.music.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

enum class ProfileImageSlot(val prefix: String) {
    AVATAR("avatar"),
    BANNER("banner"),
}

/**
 * Persists user-picked profile images (avatar and banner) into Gratia's app-private
 * storage off the main thread, validating that picked URIs decode as real images before
 * replacing any previously saved file.
 */
object ProfileImageStorage {
    private const val PROFILE_IMAGES_DIR = "profile_images"
    private val sequence = AtomicLong(0L)

    /**
     * Copies [sourceUri] to `filesDir/profile_images`, verifies it decodes to a valid bitmap
     * via bounds-only decoding, removes superseded files for [slot], and returns the saved
     * file path—or `null` if the URI cannot be opened or is not a valid image.
     */
    suspend fun persistImage(
        context: Context,
        slot: ProfileImageSlot,
        sourceUri: Uri,
    ): String? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, PROFILE_IMAGES_DIR).apply { mkdirs() }
        val uniqueStamp = "${System.currentTimeMillis()}_${sequence.incrementAndGet()}"
        val tempFile = File(dir, "tmp_${slot.prefix}_$uniqueStamp.img")

        try {
            val copiedBytes = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: -1L

            if (copiedBytes <= 0L || !tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return@withContext null
            }

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tempFile.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                tempFile.delete()
                return@withContext null
            }

            val ext = extensionForMimeType(opts.outMimeType ?: context.contentResolver.getType(sourceUri))
            val finalFile = File(dir, "${slot.prefix}_$uniqueStamp.$ext")

            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            if (!finalFile.exists() || finalFile.length() <= 0L) {
                finalFile.delete()
                return@withContext null
            }

            deleteSlotFiles(context, slot, keepFileName = finalFile.name)
            finalFile.absolutePath
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    /** Removes all stored local files for [slot] from app-private storage. */
    suspend fun clearSlotImages(
        context: Context,
        slot: ProfileImageSlot,
    ) = withContext(Dispatchers.IO) {
        deleteSlotFiles(context, slot, keepFileName = null)
    }

    fun isReadableImageFile(path: String?): Boolean {
        val trimmed = path?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val file = File(trimmed)
        return file.exists() && file.isFile && file.canRead() && file.length() > 0L
    }

    private fun deleteSlotFiles(
        context: Context,
        slot: ProfileImageSlot,
        keepFileName: String?,
    ) {
        runCatching {
            val dir = File(context.filesDir, PROFILE_IMAGES_DIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile &&
                        file.name != keepFileName &&
                        file.name.startsWith("${slot.prefix}_")
                    ) {
                        file.delete()
                    }
                }
            }
            // Clean up legacy root-level profile_{avatar,banner}_*.jpg files from earlier versions.
            context.filesDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith("profile_${slot.prefix}_")) {
                    file.delete()
                }
            }
        }
    }

    internal fun extensionForMimeType(mimeType: String?): String = when (mimeType?.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic", "image/heif" -> "heic"
        else -> "jpg"
    }
}
