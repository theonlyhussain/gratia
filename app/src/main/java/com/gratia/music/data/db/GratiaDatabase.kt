package com.gratia.music.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.gratia.music.data.dao.SongDao
import com.gratia.music.data.dao.UserProfileDao
import com.gratia.music.data.model.PlaylistEntity
import com.gratia.music.data.model.PlaylistSongCrossRef
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.UserProfileEntity
import com.gratia.music.data.model.ListeningEventEntity
import com.gratia.music.data.dao.ListeningEventDao
import com.gratia.music.data.dao.LyricsDao
import com.gratia.music.data.dao.ArtistDao
import com.gratia.music.data.dao.AlbumDao
import com.gratia.music.data.dao.ArtworkDao
import com.gratia.music.data.dao.SyncQueueDao
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.ArtistEntity
import com.gratia.music.data.model.AlbumEntity
import com.gratia.music.data.model.ArtworkEntity
import com.gratia.music.data.model.SyncQueueEntity

/**
 * Room migration from v1 to v2.
 * Adds cover art, lyrics mode, and audio quality fields to the songs table.
 * Preserves all existing data including songs, lyrics, favorites, and metadata.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Cover art fields
        db.execSQL("ALTER TABLE songs ADD COLUMN coverArtPath TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN coverSource TEXT DEFAULT NULL")

        // Lyrics mode fields
        db.execSQL("ALTER TABLE songs ADD COLUMN lyricsPlain TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN lyricsSynced TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN lyricsMode TEXT NOT NULL DEFAULT 'plain'")

        // Audio quality metadata fields
        db.execSQL("ALTER TABLE songs ADD COLUMN format TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN bitrate INTEGER DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN sampleRate INTEGER DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN fileSizeBytes INTEGER DEFAULT NULL")

        // Migrate existing lyrics data to lyricsPlain so it is not lost
        db.execSQL("UPDATE songs SET lyricsPlain = lyrics WHERE lyrics IS NOT NULL AND lyrics != ''")
    }
}

/**
 * Room migration from v2 to v3.
 * Adds user_profile table for local profile customization.
 * Safe additive migration — no existing data is touched.
 */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS user_profile (
                id TEXT NOT NULL PRIMARY KEY,
                displayName TEXT NOT NULL DEFAULT 'Music Lover',
                avatarPath TEXT DEFAULT NULL,
                bannerPath TEXT DEFAULT NULL,
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
        // Insert default profile row
        db.execSQL("INSERT OR IGNORE INTO user_profile (id, displayName, updatedAt) VALUES ('default', 'Music Lover', 0)")
    }
}

/**
 * Room migration from v3 to v4.
 * Adds listening_events table for local Listening Calendar tracking.
 * Safe additive migration.
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS listening_events (
                id TEXT NOT NULL PRIMARY KEY,
                songId TEXT NOT NULL,
                eventType TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                listenedSeconds INTEGER NOT NULL,
                source TEXT NOT NULL,
                completed INTEGER NOT NULL,
                skipped INTEGER NOT NULL
            )
        """)
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE songs ADD COLUMN skipCount INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE songs ADD COLUMN completedCount INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE songs ADD COLUMN totalListenTime INTEGER NOT NULL DEFAULT 0")

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS playlists (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT DEFAULT NULL,
                coverArtUri TEXT DEFAULT NULL,
                createdAt INTEGER NOT NULL DEFAULT 0,
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS playlist_songs (
                playlistId TEXT NOT NULL,
                songId TEXT NOT NULL,
                addedAt INTEGER NOT NULL DEFAULT 0,
                sortOrder INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(playlistId, songId)
            )
        """)

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS collections (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT DEFAULT NULL,
                coverArtUri TEXT DEFAULT NULL,
                createdAt INTEGER NOT NULL DEFAULT 0,
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS collection_songs (
                collectionId TEXT NOT NULL,
                songId TEXT NOT NULL,
                addedAt INTEGER NOT NULL DEFAULT 0,
                sortOrder INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(collectionId, songId)
            )
        """)
    }
}

/**
 * Room migration from v5 to v6.
 * Creates the lyrics table and migrates data from songs table if present.
 */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS lyrics (
                songId TEXT NOT NULL PRIMARY KEY,
                text TEXT NOT NULL,
                isSynced INTEGER NOT NULL,
                provider TEXT NOT NULL,
                offsetMs INTEGER NOT NULL,
                isManuallyEdited INTEGER NOT NULL,
                downloadDate INTEGER NOT NULL
            )
        """)
        
        // Migrate existing plain lyrics. We assume old lyrics are un-synced and provided locally.
        db.execSQL("""
            INSERT INTO lyrics (songId, text, isSynced, provider, offsetMs, isManuallyEdited, downloadDate)
            SELECT id, lyricsPlain, 0, 'legacy_migration', 0, 0, 0
            FROM songs
            WHERE lyricsPlain IS NOT NULL AND lyricsPlain != ''
        """)
        
        // Note: SQLite doesn't support DROP COLUMN easily before newer versions, 
        // so we just leave the old columns in the songs table but Room will ignore them 
        // because we removed them from the Entity.
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Create new tables
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS artists (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                pictureUrl TEXT DEFAULT NULL,
                localPicturePath TEXT DEFAULT NULL,
                pictureHash TEXT DEFAULT NULL,
                createdAt INTEGER NOT NULL DEFAULT 0,
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
        
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS albums (
                id TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                artistId TEXT DEFAULT NULL,
                releaseDate TEXT DEFAULT NULL,
                coverUrl TEXT DEFAULT NULL,
                localCoverPath TEXT DEFAULT NULL,
                coverHash TEXT DEFAULT NULL,
                createdAt INTEGER NOT NULL DEFAULT 0,
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
        
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS artwork_cache (
                id TEXT NOT NULL PRIMARY KEY,
                url TEXT NOT NULL,
                localPath TEXT NOT NULL,
                hash TEXT DEFAULT NULL,
                lastUpdated INTEGER NOT NULL DEFAULT 0
            )
        """)
        
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS sync_queue (
                id TEXT NOT NULL PRIMARY KEY,
                songId TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'QUEUED',
                retryCount INTEGER NOT NULL DEFAULT 0,
                queuedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
        
        // Add new columns to songs table
        db.execSQL("ALTER TABLE songs ADD COLUMN albumArtistId TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN trackNumber INTEGER DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN discNumber INTEGER DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN genre TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN releaseDate TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN isrc TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN bpm REAL DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN composer TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN explicit INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE songs ADD COLUMN popularity INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE songs ADD COLUMN label TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN copyright TEXT DEFAULT NULL")
        
        db.execSQL("ALTER TABLE songs ADD COLUMN lastMetadataSync INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE songs ADD COLUMN metadataSource TEXT NOT NULL DEFAULT 'local'")
    }
}

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE lyrics ADD COLUMN isWordLevel INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS lyrics_new (
                songId TEXT NOT NULL,
                text TEXT NOT NULL,
                isSynced INTEGER NOT NULL,
                provider TEXT NOT NULL,
                offsetMs INTEGER NOT NULL,
                isManuallyEdited INTEGER NOT NULL,
                downloadDate INTEGER NOT NULL,
                hash TEXT NOT NULL,
                isWordLevel INTEGER NOT NULL,
                isActiveOverride INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(songId, provider)
            )
        """)
        db.execSQL("""
            INSERT INTO lyrics_new (songId, text, isSynced, provider, offsetMs, isManuallyEdited, downloadDate, hash, isWordLevel, isActiveOverride)
            SELECT songId, text, isSynced, provider, offsetMs, isManuallyEdited, downloadDate, hash, isWordLevel, 0 FROM lyrics
        """)
        db.execSQL("DROP TABLE lyrics")
        db.execSQL("ALTER TABLE lyrics_new RENAME TO lyrics")
    }
}

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE songs ADD COLUMN providerTrackId TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN providerArtistId TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN providerAlbumId TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN artworkUrl TEXT DEFAULT NULL")
    }
}

val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE songs ADD COLUMN isDownloaded INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE songs ADD COLUMN downloadPath TEXT DEFAULT NULL")
    }
}

/**
 * Room migration from v11 to v12.
 * Adds the real provider name alongside the "automatic" slot, so the lyrics
 * screen can credit the source that actually answered instead of the slot name.
 */
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE lyrics ADD COLUMN providerName TEXT DEFAULT NULL")
    }
}

/**
 * Room migration from v12 to v13.
 * Adds the saved_artists table — the local follow list for remote artists.
 * Safe additive migration; local artists live in the existing artists table
 * and the two are never merged.
 */
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS saved_artists (
                remoteId TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                artworkUrl TEXT DEFAULT NULL,
                source TEXT NOT NULL DEFAULT 'youtube_music',
                savedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
    }
}

/**
 * Room migration from v13 to v14.
 * Adds the unified playback_history table — one row per actual playback,
 * source-aware, carrying a metadata snapshot so streamed tracks appear in the
 * timeline even when they were never persisted to `songs`.
 */
val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS playback_history (
                id TEXT NOT NULL PRIMARY KEY,
                songId TEXT NOT NULL,
                videoId TEXT DEFAULT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT DEFAULT NULL,
                artworkUrl TEXT DEFAULT NULL,
                source TEXT NOT NULL,
                playedAt INTEGER NOT NULL,
                listenedSeconds INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_history_playedAt ON playback_history(playedAt)")
    }
}

/**
 * Room migration from v14 to v15.
 * Adds the saved_albums table — the remote-album follow list, alongside the
 * saved_artists table added in v13. Safe additive migration; local albums live
 * in the existing albums table and the two identities are never merged.
 */
val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS saved_albums (
                remoteId TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                artistName TEXT DEFAULT NULL,
                artistId TEXT DEFAULT NULL,
                artworkUrl TEXT DEFAULT NULL,
                year TEXT DEFAULT NULL,
                source TEXT NOT NULL DEFAULT 'youtube_music',
                savedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
    }
}

/**
 * Room migration from v15 to v16.
 * Adds the canonical identity snapshot columns to `listening_events`, so a
 * recorded play is self-contained and the Stats/Replay aggregates no longer
 * depend on a `songs` row existing for the track (spec 12/13/58–60). Additive
 * and default-valued, so existing rows migrate without a rewrite.
 */
val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE listening_events ADD COLUMN title TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE listening_events ADD COLUMN artist TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE listening_events ADD COLUMN artistId TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE listening_events ADD COLUMN album TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE listening_events ADD COLUMN albumId TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE listening_events ADD COLUMN artworkUrl TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE listening_events ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * Room migration from v16 to v17.
 * Adds `cached_audio` table indexing temporarily playback-cached streams inside
 * Media3's `audio_cache` [SimpleCache], completely separate from downloads and local songs.
 */
val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS cached_audio (
                songId TEXT NOT NULL PRIMARY KEY,
                cacheKey TEXT NOT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT DEFAULT NULL,
                artworkUrl TEXT DEFAULT NULL,
                coverArtPath TEXT DEFAULT NULL,
                providerTrackId TEXT DEFAULT NULL,
                storageProvider TEXT NOT NULL DEFAULT 'youtube_music',
                durationMs INTEGER NOT NULL DEFAULT 0,
                cachedBytes INTEGER NOT NULL DEFAULT 0,
                contentLength INTEGER NOT NULL DEFAULT -1,
                isComplete INTEGER NOT NULL DEFAULT 0,
                cachedAt INTEGER NOT NULL DEFAULT 0,
                lastAccessedAt INTEGER NOT NULL DEFAULT 0
            )
        """)
    }
}

/**
 * Room migration from v17 to v18.
 * Adds `qualifiedPlay` to `listening_events` so Overview/Top Songs/Artists/Albums
 * share the exact same qualifying-play definition (`completed || (skipped && listened >= 30s)`).
 */
val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE listening_events ADD COLUMN qualifiedPlay INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE listening_events SET qualifiedPlay = 1 WHERE completed = 1")
    }
}

/**
 * Room migration from v18 to v19.
 * Adds nullable JSON columns storing structured per-artist credits and remote artist IDs
 * without altering or truncating the display `artist` credit.
 */
val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE songs ADD COLUMN artistNamesJson TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE songs ADD COLUMN providerArtistIdsJson TEXT DEFAULT NULL")
    }
}

/**
 * Room migration from v19 to v20.
 * Ensures the `playback_history.playedAt` index created by [MIGRATION_13_14] is
 * present even on v19 installations created fresh before [PlaybackHistoryEntity]
 * declared `@Index(value = ["playedAt"])`.
 */
val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_history_playedAt ON playback_history(playedAt)")
    }
}

/**
 * Adds provider provenance, timing granularity, matched recording metadata, and
 * pipeline version columns to `lyrics` while preserving all manual lyrics,
 * offsets, active overrides, and offline cached entries.
 */
val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val existingColumns = mutableSetOf<String>()
        db.query("PRAGMA table_info(lyrics)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) existingColumns.add(cursor.getString(nameIdx))
            }
        }
        if ("sourceId" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN sourceId TEXT")
        }
        if ("timingType" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN timingType TEXT")
        }
        if ("matchedTitle" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN matchedTitle TEXT")
        }
        if ("matchedArtist" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN matchedArtist TEXT")
        }
        if ("matchedDurationMs" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN matchedDurationMs INTEGER")
        }
        if ("matchedIsrc" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN matchedIsrc TEXT")
        }
        if ("matchedVideoId" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN matchedVideoId TEXT")
        }
        if ("pipelineVersion" !in existingColumns) {
            db.execSQL("ALTER TABLE lyrics ADD COLUMN pipelineVersion INTEGER NOT NULL DEFAULT 0")
        }
    }
}

@Database(
    entities = [
        SongEntity::class,
        PlaylistEntity::class,
        PlaylistSongCrossRef::class,
        com.gratia.music.data.model.CollectionEntity::class,
        com.gratia.music.data.model.CollectionSongCrossRef::class,
        UserProfileEntity::class,
        ListeningEventEntity::class,
        LyricsEntity::class,
        ArtistEntity::class,
        AlbumEntity::class,
        ArtworkEntity::class,
        SyncQueueEntity::class,
        com.gratia.music.data.model.SavedArtistEntity::class,
        com.gratia.music.data.model.SavedAlbumEntity::class,
        com.gratia.music.data.model.PlaybackHistoryEntity::class,
        com.gratia.music.data.model.CachedAudioEntity::class,
    ],
    version = 21,
    exportSchema = false
)
abstract class GratiaDatabase : RoomDatabase() {

    abstract fun songDao(): SongDao
    abstract fun userProfileDao(): UserProfileDao
    abstract fun listeningEventDao(): ListeningEventDao
    abstract fun playlistDao(): com.gratia.music.data.dao.PlaylistDao
    abstract fun collectionDao(): com.gratia.music.data.dao.CollectionDao
    abstract fun lyricsDao(): LyricsDao
    abstract fun artistDao(): ArtistDao
    abstract fun albumDao(): AlbumDao
    abstract fun artworkDao(): ArtworkDao
    abstract fun syncQueueDao(): SyncQueueDao
    abstract fun savedArtistDao(): com.gratia.music.data.dao.SavedArtistDao
    abstract fun savedAlbumDao(): com.gratia.music.data.dao.SavedAlbumDao
    abstract fun playbackHistoryDao(): com.gratia.music.data.dao.PlaybackHistoryDao
    abstract fun cachedAudioDao(): com.gratia.music.data.dao.CachedAudioDao

    /**
     * Atomically clears listening statistics and playback history while preserving
     * all songs, downloads, playback cache, playlists, favorites, lyrics, and artwork.
     */
    @androidx.room.Transaction
    open suspend fun clearListeningHistoryTransaction() {
        listeningEventDao().clearAllHistory()
        playbackHistoryDao().clear()
        songDao().clearAllStats()
    }

    companion object {
        @Volatile
        private var INSTANCE: GratiaDatabase? = null

        internal val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21
        )

        fun getInstance(context: Context): GratiaDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    GratiaDatabase::class.java,
                    "gratia_database"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
