package com.gratia.music.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.gratia.music.data.model.LyricsEntity

@Dao
interface LyricsDao {

    @Query("SELECT * FROM lyrics WHERE songId = :songId")
    suspend fun getLyricsForSong(songId: String): List<LyricsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLyrics(lyrics: LyricsEntity)

    @Update
    suspend fun updateLyrics(lyrics: LyricsEntity)

    @Query("DELETE FROM lyrics WHERE songId = :songId")
    suspend fun deleteLyricsForSong(songId: String)

    @androidx.room.Delete
    suspend fun delete(lyrics: LyricsEntity)

    /** Distinct tracks that have at least one non-empty cached lyric entry. */
    @Query("SELECT COUNT(DISTINCT songId) FROM lyrics WHERE TRIM(REPLACE(REPLACE(REPLACE(text, char(10), ''), char(13), ''), char(9), '')) != ''")
    fun getCachedLyricsSongCount(): kotlinx.coroutines.flow.Flow<Int>

    /** Total stored non-empty lyric versions across providers (e.g. automatic + manual). */
    @Query("SELECT COUNT(*) FROM lyrics WHERE TRIM(REPLACE(REPLACE(REPLACE(text, char(10), ''), char(13), ''), char(9), '')) != ''")
    fun getLyricsVersionCount(): kotlinx.coroutines.flow.Flow<Int>

    /** Legacy alias kept compatible: returns distinct tracks with non-empty lyrics. */
    @Query("SELECT COUNT(DISTINCT songId) FROM lyrics WHERE TRIM(REPLACE(REPLACE(REPLACE(text, char(10), ''), char(13), ''), char(9), '')) != ''")
    fun getLyricsCount(): kotlinx.coroutines.flow.Flow<Int>
}
