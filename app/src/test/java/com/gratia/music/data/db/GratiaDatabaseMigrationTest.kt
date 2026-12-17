package com.gratia.music.data.db

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gratia.music.data.model.PlaybackHistoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class GratiaDatabaseMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `migrates existing v11 database cleanly to v20 without schema validation errors`() = runBlocking {
        val dbFile: File = tempFolder.newFile("gratia_v11.db")
        createV11Database(dbFile)

        val context: Context = ApplicationProvider.getApplicationContext()
        val migratedDb = Room.databaseBuilder(
            context,
            GratiaDatabase::class.java,
            dbFile.absolutePath,
        )
            .addMigrations(*GratiaDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            // Existing rows survive and migrated queries validate the entire Room schema.
            val restoredSong = migratedDb.songDao().getSongById("song_v11")
            assertEquals("Existing Track", restoredSong?.title)

            migratedDb.playbackHistoryDao().insert(
                PlaybackHistoryEntity(
                    id = "hist_1",
                    songId = "song_v11",
                    title = "Existing Track",
                    artist = "Existing Artist",
                    source = "LOCAL",
                    playedAt = 123456L,
                ),
            )
            val recent = migratedDb.playbackHistoryDao().recentOnce(limit = 5)
            assertEquals(1, recent.size)
            assertEquals("hist_1", recent.first().id)

            // Verify index exists on playback_history.playedAt after migration.
            migratedDb.openHelper.writableDatabase.query("PRAGMA index_list(playback_history)").use { cursor ->
                var hasIndex = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(cursor.getColumnIndexOrThrow("name")) == "index_playback_history_playedAt") {
                        hasIndex = true
                        break
                    }
                }
                assertTrue("Expected index_playback_history_playedAt after migration", hasIndex)
            }
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `migrates v19 database missing playedAt index cleanly to v20`() = runBlocking {
        val dbFile: File = tempFolder.newFile("gratia_v19_no_index.db")
        createV11Database(dbFile)
        val rawDb = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            // Simulate a v19 install created fresh before PlaybackHistoryEntity declared @Index("playedAt").
            val sqliteWrapper = object : androidx.sqlite.db.SupportSQLiteDatabase by
                androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                    androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(
                        ApplicationProvider.getApplicationContext(),
                    ).name(dbFile.absolutePath).callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(19) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                        override fun onUpgrade(
                            db: androidx.sqlite.db.SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    }).build(),
                ).writableDatabase {}
            MIGRATION_11_12.migrate(sqliteWrapper)
            MIGRATION_12_13.migrate(sqliteWrapper)
            MIGRATION_13_14.migrate(sqliteWrapper)
            MIGRATION_14_15.migrate(sqliteWrapper)
            MIGRATION_15_16.migrate(sqliteWrapper)
            MIGRATION_16_17.migrate(sqliteWrapper)
            MIGRATION_17_18.migrate(sqliteWrapper)
            MIGRATION_18_19.migrate(sqliteWrapper)
            sqliteWrapper.execSQL("DROP INDEX IF EXISTS index_playback_history_playedAt")
            sqliteWrapper.version = 19
            sqliteWrapper.close()
        } finally {
            rawDb.close()
        }

        val context: Context = ApplicationProvider.getApplicationContext()
        val migratedDb = Room.databaseBuilder(
            context,
            GratiaDatabase::class.java,
            dbFile.absolutePath,
        )
            .addMigrations(*GratiaDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            migratedDb.playbackHistoryDao().insert(
                PlaybackHistoryEntity(
                    id = "hist_v19",
                    songId = "song_v11",
                    title = "Existing Track",
                    artist = "Existing Artist",
                    source = "LOCAL",
                    playedAt = 999L,
                ),
            )
            assertEquals(1, migratedDb.playbackHistoryDao().recentOnce(5).size)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `migrates v20 database to v21 preserving manual lyrics offsets and legacy LRCLIB rows`() = runBlocking {
        val dbFile: File = tempFolder.newFile("gratia_v20_lyrics.db")
        createV11Database(dbFile)
        val context: Context = ApplicationProvider.getApplicationContext()
        val sqliteWrapper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(20) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        ).writableDatabase
        try {
            MIGRATION_11_12.migrate(sqliteWrapper)
            MIGRATION_12_13.migrate(sqliteWrapper)
            MIGRATION_13_14.migrate(sqliteWrapper)
            MIGRATION_14_15.migrate(sqliteWrapper)
            MIGRATION_15_16.migrate(sqliteWrapper)
            MIGRATION_16_17.migrate(sqliteWrapper)
            MIGRATION_17_18.migrate(sqliteWrapper)
            MIGRATION_18_19.migrate(sqliteWrapper)
            MIGRATION_19_20.migrate(sqliteWrapper)
            sqliteWrapper.execSQL(
                """
                INSERT INTO lyrics (songId, text, isSynced, provider, providerName, offsetMs, isManuallyEdited, downloadDate, hash, isWordLevel, isActiveOverride)
                VALUES ('song_v11', '[00:10.00]Legacy LRCLIB line', 1, 'automatic', 'LRCLIB', 250, 0, 1000, 'h1', 0, 0)
                """.trimIndent()
            )
            sqliteWrapper.execSQL(
                """
                INSERT INTO lyrics (songId, text, isSynced, provider, providerName, offsetMs, isManuallyEdited, downloadDate, hash, isWordLevel, isActiveOverride)
                VALUES ('song_v11', '[00:05.00]Custom edited line', 1, 'manual', 'Manual', -400, 1, 2000, 'h2', 0, 1)
                """.trimIndent()
            )
            sqliteWrapper.version = 20
        } finally {
            sqliteWrapper.close()
        }

        val migratedDb = Room.databaseBuilder(context, GratiaDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*GratiaDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val allLyrics = migratedDb.lyricsDao().getLyricsForSong("song_v11")
            assertEquals(2, allLyrics.size)
            val autoRow = allLyrics.first { it.provider == "automatic" }
            assertEquals("LRCLIB", autoRow.providerName)
            assertEquals(250L, autoRow.offsetMs)
            assertEquals(0, autoRow.pipelineVersion)
            assertTrue(com.gratia.music.lyrics.LyricsValidator.needsPipelineUpgrade(autoRow))

            val manualRow = allLyrics.first { it.provider == "manual" }
            assertEquals("[00:05.00]Custom edited line", manualRow.text)
            assertEquals(-400L, manualRow.offsetMs)
            assertTrue(manualRow.isActiveOverride)
            assertTrue(manualRow.isManuallyEdited)
            assertEquals(false, com.gratia.music.lyrics.LyricsValidator.needsPipelineUpgrade(manualRow))
        } finally {
            migratedDb.close()
        }
    }

    private fun createV11Database(dbFile: File) {
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            db.execSQL("CREATE TABLE `songs` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT, `albumArtistId` TEXT, `trackNumber` INTEGER, `discNumber` INTEGER, `genre` TEXT, `releaseDate` TEXT, `isrc` TEXT, `bpm` REAL, `composer` TEXT, `explicit` INTEGER NOT NULL, `popularity` INTEGER NOT NULL, `label` TEXT, `copyright` TEXT, `mood` TEXT, `language` TEXT, `tags` TEXT, `aliases` TEXT, `lastMetadataSync` INTEGER NOT NULL, `metadataSource` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `storageProvider` TEXT NOT NULL, `storageAccountId` TEXT, `storageFileId` TEXT, `storagePath` TEXT, `localUri` TEXT, `mimeType` TEXT, `fileName` TEXT, `providerTrackId` TEXT, `providerArtistId` TEXT, `providerAlbumId` TEXT, `artworkUrl` TEXT, `format` TEXT, `bitrate` INTEGER, `sampleRate` INTEGER, `fileSizeBytes` INTEGER, `isDownloaded` INTEGER NOT NULL, `downloadPath` TEXT, `coverArtPath` TEXT, `coverSource` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `isFavorite` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, `skipCount` INTEGER NOT NULL, `completedCount` INTEGER NOT NULL, `totalListenTime` INTEGER NOT NULL, `lastPlayedAt` INTEGER, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT, `coverArtUri` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `playlist_songs` (`playlistId` TEXT NOT NULL, `songId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `songId`))")
            db.execSQL("CREATE TABLE `collections` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT, `coverArtUri` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `collection_songs` (`collectionId` TEXT NOT NULL, `songId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`collectionId`, `songId`))")
            db.execSQL("CREATE TABLE `user_profile` (`id` TEXT NOT NULL, `displayName` TEXT NOT NULL, `avatarPath` TEXT, `bannerPath` TEXT, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `listening_events` (`id` TEXT NOT NULL, `songId` TEXT NOT NULL, `eventType` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `listenedSeconds` INTEGER NOT NULL, `source` TEXT NOT NULL, `completed` INTEGER NOT NULL, `skipped` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `lyrics` (`songId` TEXT NOT NULL, `text` TEXT NOT NULL, `isSynced` INTEGER NOT NULL, `provider` TEXT NOT NULL, `offsetMs` INTEGER NOT NULL, `isManuallyEdited` INTEGER NOT NULL, `downloadDate` INTEGER NOT NULL, `hash` TEXT NOT NULL, `isWordLevel` INTEGER NOT NULL, `isActiveOverride` INTEGER NOT NULL, PRIMARY KEY(`songId`, `provider`))")
            db.execSQL("CREATE TABLE `artists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `pictureUrl` TEXT, `localPicturePath` TEXT, `pictureHash` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `albums` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `artistId` TEXT, `releaseDate` TEXT, `coverUrl` TEXT, `localCoverPath` TEXT, `coverHash` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `artwork_cache` (`id` TEXT NOT NULL, `url` TEXT NOT NULL, `localPath` TEXT NOT NULL, `hash` TEXT, `lastUpdated` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE `sync_queue` (`id` TEXT NOT NULL, `songId` TEXT NOT NULL, `status` TEXT NOT NULL, `retryCount` INTEGER NOT NULL, `queuedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("INSERT INTO songs (id, title, artist, explicit, popularity, lastMetadataSync, metadataSource, durationMs, storageProvider, isDownloaded, createdAt, updatedAt, isFavorite, playCount, skipCount, completedCount, totalListenTime) VALUES ('song_v11', 'Existing Track', 'Existing Artist', 0, 0, 0, 'local', 180000, 'local', 0, 1, 1, 0, 0, 0, 0, 0)")
            db.version = 11
        } finally {
            db.close()
        }
    }
}
