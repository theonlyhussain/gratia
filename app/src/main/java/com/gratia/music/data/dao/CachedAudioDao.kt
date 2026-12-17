package com.gratia.music.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gratia.music.data.model.CachedAudioEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CachedAudioDao {

    @Query("SELECT * FROM cached_audio WHERE isComplete = 1 ORDER BY lastAccessedAt DESC")
    fun observeCompleteCachedAudio(): Flow<List<CachedAudioEntity>>

    @Query("SELECT * FROM cached_audio ORDER BY lastAccessedAt DESC")
    suspend fun getAllOnce(): List<CachedAudioEntity>

    @Query("SELECT * FROM cached_audio WHERE songId = :songId LIMIT 1")
    suspend fun getBySongId(songId: String): CachedAudioEntity?

    @Query("SELECT * FROM cached_audio WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByCacheKey(cacheKey: String): CachedAudioEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: CachedAudioEntity)

    @Query("UPDATE cached_audio SET lastAccessedAt = :lastAccessedAt WHERE songId = :songId")
    suspend fun updateLastAccessed(songId: String, lastAccessedAt: Long)

    @Query("DELETE FROM cached_audio WHERE songId = :songId")
    suspend fun deleteBySongId(songId: String)

    @Query("DELETE FROM cached_audio WHERE songId IN (:songIds)")
    suspend fun deleteBySongIds(songIds: List<String>)

    @Query("DELETE FROM cached_audio")
    suspend fun clearAll()
}
