package com.gratia.music.data.repository

import com.gratia.music.data.dao.SongDao
import com.gratia.music.data.metadata.GenreNormalizer
import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SongRepository(private val songDao: SongDao) {

    fun getAllSongs(): Flow<List<SongEntity>> = songDao.getAllSongs()

    suspend fun getAllSongsOnce(): List<SongEntity> = songDao.getAllSongsOnce()

    suspend fun getSongById(id: String): SongEntity? = songDao.getSongById(id)

    suspend fun getSongByLocalUri(localUri: String): SongEntity? = songDao.getSongByLocalUri(localUri)

    suspend fun getSongByDownloadPath(downloadPath: String): SongEntity? = songDao.getSongByDownloadPath(downloadPath)

    suspend fun getSongByStoragePath(storagePath: String): SongEntity? = songDao.getSongByStoragePath(storagePath)

    suspend fun countSongsUsingCoverArt(coverPath: String, excludeSongId: String): Int =
        songDao.countSongsUsingCoverArt(coverPath, excludeSongId)

    fun getSongByIdFlow(id: String): Flow<SongEntity?> = songDao.getSongByIdFlow(id)
    
    suspend fun getSongsByArtistDirect(artist: String): List<SongEntity> = songDao.getSongsByArtistDirect(artist)

    fun getFavorites(): Flow<List<SongEntity>> = songDao.getFavorites()

    fun getFavoritesCount(): Flow<Int> = songDao.getFavoritesCount()

    fun getRecentlyPlayed(limit: Int = 20): Flow<List<SongEntity>> =
        songDao.getRecentlyPlayed(limit)

    fun getDiscoverySongs(limit: Int = 20): Flow<List<SongEntity>> =
        songDao.getDiscoverySongs(limit)

    fun getMostPlayed(limit: Int = 20): Flow<List<SongEntity>> =
        songDao.getMostPlayed(limit)

    fun getLastAdded(limit: Int = 20): Flow<List<SongEntity>> =
        songDao.getLastAdded(limit)

    /**
     * Genuine "recently added" events — downloads Gratia itself completed.
     *
     * Distinct from [getLastAdded], which orders by `createdAt` and therefore
     * counts a scanned local file as "added" the moment discovery saw it.
     */
    fun getRecentlyDownloaded(limit: Int = 20): Flow<List<SongEntity>> =
        songDao.getRecentlyDownloaded(limit)

    /** Every Gratia-managed download, newest first — the downloads manager's source. */
    fun getDownloaded(): Flow<List<SongEntity>> = songDao.getDownloadedSongs()

    fun getRecentArtists(limit: Int = 10): Flow<List<String>> =
        songDao.getRecentArtists(limit)

    fun search(query: String): Flow<List<SongEntity>> = songDao.search(query)

    suspend fun searchByLyrics(query: String): List<SongEntity> = songDao.searchByLyrics(query)

    suspend fun getSongsWithoutCover(): List<SongEntity> = songDao.getSongsWithoutCover()

    suspend fun insertSong(song: SongEntity) = songDao.insertSong(song)

    suspend fun insertSongIfAbsent(song: SongEntity) = songDao.insertSongIfAbsent(song)

    suspend fun markDownloadComplete(
        id: String,
        downloadPath: String,
        fileSizeBytes: Long,
        format: String?,
        bitrate: Int?,
    ) = songDao.markDownloadComplete(id, downloadPath, fileSizeBytes, format, bitrate)

    suspend fun updateSong(song: SongEntity) = songDao.updateSong(song)

    suspend fun deleteSong(song: SongEntity) = songDao.deleteSong(song)
    
    suspend fun deleteSongs(songs: List<SongEntity>) = songDao.deleteSongs(songs)

    suspend fun removeOrphanedSongs(): Int {
        val allSongs = songDao.getAllSongsOnce()
        val orphaned = allSongs.filter { 
            it.storagePath != null && !java.io.File(it.storagePath).exists() 
        }
        if (orphaned.isNotEmpty()) {
            songDao.deleteSongs(orphaned)
        }
        return orphaned.size
    }

    suspend fun toggleFavorite(id: String, isFavorite: Boolean) =
        songDao.setFavorite(id, isFavorite)

    suspend fun incrementPlayCount(id: String) = songDao.incrementPlayCount(id)

    suspend fun incrementListenTime(id: String, timeMs: Long) = songDao.incrementListenTime(id, timeMs)
    fun getSongCount(): Flow<Int> = songDao.getSongCount()

    suspend fun updateCoverArt(id: String, path: String, source: String) =
        songDao.updateCoverArt(id, path, source)

    suspend fun updateGenre(id: String, genre: String) {
        val normalized = GenreNormalizer.normalizeStoredTag(genre) ?: return
        songDao.updateGenre(id, normalized)
    }

    fun getDistinctGenres(): Flow<List<String>> = songDao.getAllSongs().map { songs ->
        GenreNormalizer.groupSongsByGenre(songs).map { it.first }
    }

    fun getSongsByGenre(genre: String): Flow<List<SongEntity>> = songDao.getAllSongs().map { songs ->
        GenreNormalizer.songsMatchingGenre(songs, genre)
    }

    suspend fun getRandomSongByGenreExcludingArtist(genre: String, excludedArtist: String): SongEntity? = songDao.getRandomSongByGenreExcludingArtist(genre, excludedArtist)

    suspend fun getRandomSongByGenre(genre: String): SongEntity? = songDao.getRandomSongByGenre(genre)

    suspend fun getRandomSongExcludingGenre(excludedGenre: String): SongEntity? = songDao.getRandomSongExcludingGenre(excludedGenre)

    suspend fun getRandomSongExcludingArtist(excludedArtist: String): SongEntity? = songDao.getRandomSongExcludingArtist(excludedArtist)

    suspend fun getRandomSong(): SongEntity? = songDao.getRandomSong()

    suspend fun updateDownloadState(id: String, isDownloaded: Boolean, downloadPath: String?) = songDao.updateDownloadState(id, isDownloaded, downloadPath)
}
