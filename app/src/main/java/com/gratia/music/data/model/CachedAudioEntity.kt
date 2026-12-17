package com.gratia.music.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Metadata index for a remote track whose audio stream is cached inside
 * Media3's single `audio_cache` [SimpleCache][androidx.media3.datasource.cache.SimpleCache].
 *
 * Distinct from:
 * - Explicitly downloaded tracks (`SongEntity.isDownloaded`).
 * - Local MediaStore tracks (`storageProvider == "local"`).
 * - Cached lyrics (`LyricsEntity`) or artwork cache.
 *
 * Rows with [isComplete] == false represent partial buffer spans only and are
 * never presented in the Cached UI as full cached songs.
 */
@Entity(tableName = "cached_audio")
data class CachedAudioEntity(
    @PrimaryKey val songId: String,
    val cacheKey: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String? = null,
    val coverArtPath: String? = null,
    val providerTrackId: String? = null,
    val storageProvider: String = "youtube_music",
    val durationMs: Long = 0L,
    val cachedBytes: Long = 0L,
    val contentLength: Long = -1L,
    val isComplete: Boolean = false,
    val cachedAt: Long = System.currentTimeMillis(),
    val lastAccessedAt: Long = System.currentTimeMillis(),
) {
    fun toSongEntity(): SongEntity = SongEntity(
        id = songId,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        storageProvider = storageProvider,
        providerTrackId = providerTrackId ?: songId.removePrefix("ytm_"),
        artworkUrl = artworkUrl,
        coverArtPath = coverArtPath ?: artworkUrl,
        createdAt = cachedAt,
        updatedAt = lastAccessedAt,
    )
}
