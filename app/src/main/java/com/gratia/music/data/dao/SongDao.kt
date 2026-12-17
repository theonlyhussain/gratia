package com.gratia.music.data.dao

import androidx.room.*
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SongDao {

    @Query("SELECT * FROM songs ORDER BY createdAt DESC")
    fun getAllSongs(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs ORDER BY createdAt DESC")
    suspend fun getAllSongsOnce(): List<SongEntity>

    @Query("SELECT * FROM songs WHERE id = :id")
    suspend fun getSongById(id: String): SongEntity?

    @Query("SELECT * FROM songs WHERE id = :id")
    fun getSongByIdFlow(id: String): Flow<SongEntity?>
    
    @Query("SELECT * FROM songs WHERE artist LIKE '%' || :artist || '%' ORDER BY playCount DESC")
    suspend fun getSongsByArtistDirect(artist: String): List<SongEntity>

    @Query("SELECT * FROM songs WHERE isFavorite = 1 ORDER BY updatedAt DESC")
    fun getFavorites(): Flow<List<SongEntity>>

    @Query("SELECT COUNT(*) FROM songs WHERE isFavorite = 1")
    fun getFavoritesCount(): Flow<Int>

    @Query("SELECT * FROM songs WHERE lastPlayedAt IS NOT NULL ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun getRecentlyPlayed(limit: Int = 20): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE playCount > 0 ORDER BY playCount DESC LIMIT :limit")
    fun getMostPlayed(limit: Int = 20): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs ORDER BY createdAt DESC LIMIT :limit")
    fun getLastAdded(limit: Int = 20): Flow<List<SongEntity>>

    /**
     * Genuine "recently added" events: tracks Gratia itself fetched.
     *
     * [getLastAdded] orders by `createdAt`, which for a scanned local file is
     * simply when the scanner first saw it — discovery, not addition. Only a
     * download is an event the user caused, so only downloads are eligible here,
     * and `updatedAt` is when the download completed.
     */
    @Query("SELECT * FROM songs WHERE isDownloaded = 1 ORDER BY updatedAt DESC LIMIT :limit")
    fun getRecentlyDownloaded(limit: Int = 20): Flow<List<SongEntity>>

    /**
     * Everything Gratia itself downloaded — the full list, not a preview.
     *
     * [getRecentlyDownloaded] is capped for a Home shelf; a downloads manager
     * has to be able to show (and account for) every track, so this query has
     * no limit. Ordered newest first, matching the shelf it feeds.
     */
    @Query("SELECT * FROM songs WHERE isDownloaded = 1 ORDER BY updatedAt DESC")
    fun getDownloadedSongs(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE isDownloaded = 1 ORDER BY updatedAt DESC")
    suspend fun getDownloadedSongsOnce(): List<SongEntity>

    @Query("SELECT DISTINCT artist FROM songs WHERE lastPlayedAt IS NOT NULL ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun getRecentArtists(limit: Int = 10): Flow<List<String>>

    @Query("""
        SELECT * FROM songs 
        ORDER BY 
            CASE 
                WHEN title IS NOT NULL AND title != '' AND artist IS NOT NULL AND artist != '' AND artist != '<unknown>' THEN 0 
                WHEN title IS NOT NULL AND title != '' OR artist IS NOT NULL AND artist != '' THEN 1 
                ELSE 2 
            END ASC, 
            playCount ASC,
            id ASC
        LIMIT :limit
    """)
    fun getDiscoverySongs(limit: Int = 20): Flow<List<SongEntity>>

    @Query("""
        SELECT * FROM songs WHERE 
        title LIKE '%' || :query || '%' OR 
        artist LIKE '%' || :query || '%' OR 
        album LIKE '%' || :query || '%' OR 
        mood LIKE '%' || :query || '%' OR 
        language LIKE '%' || :query || '%' OR 
        tags LIKE '%' || :query || '%' OR 
        aliases LIKE '%' || :query || '%' OR 
        id IN (SELECT songId FROM lyrics WHERE text LIKE '%' || :query || '%')
        ORDER BY 
            CASE WHEN title LIKE '%' || :query || '%' THEN 0
                 WHEN artist LIKE '%' || :query || '%' THEN 1
                 WHEN album LIKE '%' || :query || '%' THEN 2
                 WHEN id IN (SELECT songId FROM lyrics WHERE text LIKE '%' || :query || '%') THEN 3
                 ELSE 4
            END,
            playCount DESC
    """)
    fun search(query: String): Flow<List<SongEntity>>

    @Query("""
        SELECT * FROM songs WHERE 
        id IN (SELECT songId FROM lyrics WHERE text LIKE '%' || :query || '%')
    """)
    suspend fun searchByLyrics(query: String): List<SongEntity>

    /** Get songs that have no cover art and have a local URI for backfill */
    @Query("SELECT * FROM songs WHERE coverArtPath IS NULL AND localUri IS NOT NULL")
    suspend fun getSongsWithoutCover(): List<SongEntity>

    @Query("SELECT * FROM songs WHERE localUri = :localUri LIMIT 1")
    suspend fun getSongByLocalUri(localUri: String): SongEntity?

    @Query("SELECT * FROM songs WHERE downloadPath = :downloadPath LIMIT 1")
    suspend fun getSongByDownloadPath(downloadPath: String): SongEntity?

    @Query("SELECT * FROM songs WHERE storagePath = :storagePath LIMIT 1")
    suspend fun getSongByStoragePath(storagePath: String): SongEntity?

    @Query("SELECT COUNT(*) FROM songs WHERE coverArtPath = :coverPath AND id != :excludeSongId")
    suspend fun countSongsUsingCoverArt(coverPath: String, excludeSongId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSong(song: SongEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongIfAbsent(song: SongEntity)

    @Update
    suspend fun updateSong(song: SongEntity)

    @Delete
    suspend fun deleteSong(song: SongEntity)

    @Delete
    suspend fun deleteSongs(songs: List<SongEntity>)

    @Query("UPDATE songs SET isFavorite = :isFavorite, updatedAt = :now WHERE id = :id")
    suspend fun setFavorite(id: String, isFavorite: Boolean, now: Long = System.currentTimeMillis())

    @Query("UPDATE songs SET playCount = playCount + 1, lastPlayedAt = :now WHERE id = :id")
    suspend fun incrementPlayCount(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE songs SET lastPlayedAt = :now WHERE id = :id")
    suspend fun updateLastPlayedAt(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE songs SET totalListenTime = totalListenTime + :timeMs WHERE id = :id")
    suspend fun incrementListenTime(id: String, timeMs: Long)

    @Query("SELECT COUNT(*) FROM songs")
    fun getSongCount(): Flow<Int>

    @Query("UPDATE songs SET playCount = 0, totalListenTime = 0, lastPlayedAt = NULL")
    suspend fun clearAllStats()

    @Query("UPDATE songs SET coverArtPath = :path, coverSource = :source, updatedAt = :now WHERE id = :id")
    suspend fun updateCoverArt(id: String, path: String, source: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE songs SET genre = :genre, updatedAt = :now WHERE id = :id")
    suspend fun updateGenre(id: String, genre: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE songs SET durationMs = :durationMs, updatedAt = :now WHERE id = :id AND durationMs <= 0")
    suspend fun updateDurationMsIfMissing(id: String, durationMs: Long, now: Long = System.currentTimeMillis())

    @Query("SELECT DISTINCT genre FROM songs WHERE genre IS NOT NULL AND genre != '' ORDER BY genre ASC")
    fun getDistinctGenres(): Flow<List<String>>

    @Query("SELECT * FROM songs WHERE genre = :genre ORDER BY title ASC")
    fun getSongsByGenre(genre: String): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE genre = :genre AND artist != :excludedArtist ORDER BY playCount ASC, RANDOM() LIMIT 1")
    suspend fun getRandomSongByGenreExcludingArtist(genre: String, excludedArtist: String): SongEntity?

    @Query("SELECT * FROM songs WHERE genre = :genre ORDER BY playCount ASC, RANDOM() LIMIT 1")
    suspend fun getRandomSongByGenre(genre: String): SongEntity?

    @Query("SELECT * FROM songs WHERE genre != :excludedGenre ORDER BY playCount ASC, RANDOM() LIMIT 1")
    suspend fun getRandomSongExcludingGenre(excludedGenre: String): SongEntity?

    @Query("SELECT * FROM songs WHERE artist != :excludedArtist ORDER BY playCount ASC, RANDOM() LIMIT 1")
    suspend fun getRandomSongExcludingArtist(excludedArtist: String): SongEntity?

    @Query("SELECT * FROM songs ORDER BY playCount ASC, RANDOM() LIMIT 1")
    suspend fun getRandomSong(): SongEntity?

    @Query("UPDATE songs SET isDownloaded = :isDownloaded, downloadPath = :downloadPath, updatedAt = :now WHERE id = :id")
    suspend fun updateDownloadState(id: String, isDownloaded: Boolean, downloadPath: String?, now: Long = System.currentTimeMillis())

    @Query("""
        UPDATE songs SET
            isDownloaded = 1,
            downloadPath = :downloadPath,
            fileSizeBytes = :fileSizeBytes,
            format = COALESCE(:format, format),
            bitrate = COALESCE(:bitrate, bitrate),
            updatedAt = :now
        WHERE id = :id
    """)
    suspend fun markDownloadComplete(
        id: String,
        downloadPath: String,
        fileSizeBytes: Long,
        format: String?,
        bitrate: Int?,
        now: Long = System.currentTimeMillis(),
    )
}
