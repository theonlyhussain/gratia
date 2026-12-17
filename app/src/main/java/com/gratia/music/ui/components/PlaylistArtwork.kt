package com.gratia.music.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.gratia.music.artwork.ArtworkUrlTransformer
import com.gratia.music.data.model.PlaylistEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Canonical resolved artwork for a [PlaylistEntity]:
 * 1. Valid custom playlist cover (`coverArtUri`).
 * 2. Song cover / 2x2 collage derived from playlist tracks.
 * 3. Default empty/no-artwork placeholder.
 */
sealed interface PlaylistArtworkSource {
    data class CustomCover(val source: String) : PlaylistArtworkSource
    data class Collage(val songArtworks: List<String>) : PlaylistArtworkSource
    data object Placeholder : PlaylistArtworkSource
}

object PlaylistArtworkResolver {

    /**
     * Resolves playlist artwork strictly honoring custom-cover > song-collage > placeholder.
     *
     * Injectable [localFileValidator] and [contentUriValidator] make this 100% testable
     * in pure JVM unit tests.
     */
    fun resolve(
        customCoverUri: String?,
        songs: List<SongEntity>,
        localFileValidator: (String) -> Boolean = ::defaultLocalFileValidator,
        contentUriValidator: (String) -> Boolean = { true },
    ): PlaylistArtworkSource {
        val custom = customCoverUri?.trim()?.takeIf { it.isNotBlank() }
        if (custom != null && isValidCoverSource(custom, localFileValidator, contentUriValidator)) {
            return PlaylistArtworkSource.CustomCover(custom)
        }

        val trackCovers = songs.asSequence()
            .mapNotNull { song ->
                val candidate = song.coverArtPath?.takeIf {
                    isValidCoverSource(it, localFileValidator, contentUriValidator)
                } ?: song.artworkUrl?.takeIf { ArtworkUrlTransformer.isRemoteHttpUrl(it) }
                candidate?.trim()?.takeIf { it.isNotBlank() }
            }
            .distinctBy { ArtworkUrlTransformer.canonicalIdentity(it) ?: it }
            .take(4)
            .toList()

        return if (trackCovers.isNotEmpty()) {
            PlaylistArtworkSource.Collage(trackCovers)
        } else {
            PlaylistArtworkSource.Placeholder
        }
    }

    fun isValidCoverSource(
        source: String?,
        localFileValidator: (String) -> Boolean = ::defaultLocalFileValidator,
        contentUriValidator: (String) -> Boolean = { true },
    ): Boolean {
        val trimmed = source?.trim()?.takeIf { it.isNotBlank() } ?: return false
        return when {
            ArtworkUrlTransformer.isRemoteHttpUrl(trimmed) -> true
            trimmed.startsWith("content://", ignoreCase = true) -> contentUriValidator(trimmed)
            trimmed.startsWith("file://", ignoreCase = true) -> {
                val path = runCatching { Uri.parse(trimmed).path }.getOrNull()
                !path.isNullOrBlank() && localFileValidator(path)
            }
            else -> localFileValidator(trimmed)
        }
    }

    fun defaultLocalFileValidator(path: String): Boolean {
        val file = File(path)
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) {
            return false
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }
}

object PlaylistCoverStorage {
    private const val COVERS_DIR = "playlist_covers"

    /**
     * Copies a picked [sourceUri] safely into internal app storage (`filesDir/playlist_covers`),
     * validates that the bytes decode to a real image, removes previous cover files for
     * [playlistId], and returns a fresh timestamped path (eliminating stale Coil cache hits).
     */
    suspend fun persistCustomCover(
        context: Context,
        playlistId: String,
        sourceUri: Uri,
    ): String? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, COVERS_DIR).apply { mkdirs() }
        val tempFile = File(dir, "tmp_${playlistId}_${System.currentTimeMillis()}.img")
        try {
            val copied = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
                true
            } ?: false

            if (!copied || !tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return@withContext null
            }

            // Reject non-image or corrupt files before storing/persisting to Room.
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tempFile.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                tempFile.delete()
                return@withContext null
            }

            deleteCovers(context, playlistId)

            val finalFile = File(dir, "cover_${playlistId}_${System.currentTimeMillis()}.jpg")
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            finalFile.absolutePath
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    fun deleteCovers(context: Context, playlistId: String) {
        runCatching {
            val dir = File(context.filesDir, COVERS_DIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    if (file.name.startsWith("cover_${playlistId}_")) {
                        file.delete()
                    }
                }
            }
            File(context.filesDir, "playlist_cover_${playlistId}.jpg").delete()
        }
    }
}

/**
 * Shared playlist cover renderer used across Playlist lists, Library tiles,
 * PlaylistDetail hero, and Add-to-Playlist pickers.
 */
@Composable
fun PlaylistArtwork(
    playlist: PlaylistEntity,
    songs: List<SongEntity>,
    size: Dp? = 56.dp,
    cornerRadius: Dp = 12.dp,
    sizePx: Int = MEDIUM_ARTWORK_PX,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resolved = remember(playlist.coverArtUri, playlist.updatedAt, songs) {
        PlaylistArtworkResolver.resolve(
            customCoverUri = playlist.coverArtUri,
            songs = songs,
            localFileValidator = PlaylistArtworkResolver::defaultLocalFileValidator,
            contentUriValidator = { uriStr ->
                runCatching {
                    context.contentResolver.openAssetFileDescriptor(Uri.parse(uriStr), "r")?.use {
                        it.length != 0L
                    } ?: false
                }.getOrDefault(false)
            },
        )
    }

    val boxModifier = modifier
        .let { if (size != null) it.size(size) else it.fillMaxWidth().aspectRatio(1f) }
        .clip(RoundedCornerShape(cornerRadius))
        .background(GratiaTheme.colors.surfaceHover)

    Box(modifier = boxModifier) {
        when (resolved) {
            is PlaylistArtworkSource.CustomCover -> {
                val request = rememberArtworkRequest(
                    coverArtPath = resolved.source,
                    sizePx = sizePx,
                    crossfadeMs = 150,
                    coverSource = "custom_playlist",
                )
                if (request != null) {
                    AsyncImage(
                        model = request,
                        contentDescription = "${playlist.name} cover",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    PlaylistFallback(
                        size = size ?: 160.dp,
                        cornerRadius = cornerRadius,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            is PlaylistArtworkSource.Collage -> {
                val covers = resolved.songArtworks
                if (covers.size < 4) {
                    val request = rememberArtworkRequest(
                        coverArtPath = covers[0],
                        sizePx = sizePx,
                        crossfadeMs = 150,
                    )
                    if (request != null) {
                        AsyncImage(
                            model = request,
                            contentDescription = "${playlist.name} cover",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        PlaylistFallback(
                            size = size ?: 160.dp,
                            cornerRadius = cornerRadius,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    val halfPx = (sizePx / 2).coerceAtLeast(ROW_ARTWORK_PX)
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            TileCover(covers[0], halfPx, Modifier.weight(1f).fillMaxHeight())
                            TileCover(covers[1], halfPx, Modifier.weight(1f).fillMaxHeight())
                        }
                        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            TileCover(covers[2], halfPx, Modifier.weight(1f).fillMaxHeight())
                            TileCover(covers[3], halfPx, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
            is PlaylistArtworkSource.Placeholder -> {
                PlaylistFallback(
                    size = size ?: 160.dp,
                    cornerRadius = cornerRadius,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun TileCover(source: String, sizePx: Int, modifier: Modifier) {
    val request = rememberArtworkRequest(
        coverArtPath = source,
        sizePx = sizePx,
        crossfadeMs = 150,
    )
    if (request != null) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(modifier = modifier.background(GratiaTheme.colors.surface))
    }
}
