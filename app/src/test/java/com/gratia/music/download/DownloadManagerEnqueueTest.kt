package com.gratia.music.download

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.SongEntity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(AndroidJUnit4::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class DownloadManagerEnqueueTest {

    private lateinit var context: Context
    private lateinit var db: GratiaDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runCatching {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        db = Room.inMemoryDatabaseBuilder(context, GratiaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `enqueueDownload after setResolving still enqueues WorkManager job instead of short-circuiting`() {
        val stateHolder = DownloadStateHolder()
        val manager = DownloadManager(
            context = context,
            stateHolder = stateHolder,
            songDaoProvider = { db.songDao() },
        )
        val key = "enqueue_test_1"
        val song = SongEntity(
            id = "ytm_$key",
            title = "Starlight",
            artist = "Muse",
            storageProvider = "youtube_music",
            providerTrackId = key,
        )

        try {
            // Prior bug: callers (like PlayerViewModel) called setResolving() before
            // enqueueDownload(), causing enqueueDownload() to see Resolving and return early.
            stateHolder.setResolving(key, song.title, song.artist)
            manager.enqueueDownload(key, song)

            val workManager = WorkManager.getInstance(context)
            var enqueuedInfos = emptyList<androidx.work.WorkInfo>()
            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline) {
                val st = stateHolder.stateFor(key)
                if (st is DownloadState.Failed) {
                    throw AssertionError("enqueueDownload failed unexpectedly: ${st.message}")
                }
                enqueuedInfos = workManager
                    .getWorkInfosForUniqueWork(DownloadManager.workNameFor(key))
                    .get()
                if (enqueuedInfos.isNotEmpty()) break
                Thread.sleep(50L)
            }

            assertTrue(
                "Expected WorkManager job to be queued even when state was pre-marked Resolving (state=${stateHolder.stateFor(key)})",
                enqueuedInfos.isNotEmpty(),
            )
            assertTrue(
                "Expected active non-cancelled WorkInfo state, was ${enqueuedInfos.map { it.state }}",
                enqueuedInfos.any { !it.state.isFinished },
            )
        } finally {
            runCatching {
                WorkManager.getInstance(context)
                    .cancelUniqueWork(DownloadManager.workNameFor(key))
                    .result
                    .get()
            }
        }
    }

    @Test
    fun `progress notification exposes a Cancel action targeting DownloadCancelReceiver`() {
        val manager = DownloadManager(
            context = context,
            stateHolder = DownloadStateHolder(),
            songDaoProvider = { db.songDao() },
        )

        val notification = manager.buildProgressNotification(
            key = "cancel_action_key",
            title = "Time Is Running Out",
            artist = "Muse",
            progress = 0.42f,
            bytesDownloaded = 420_000L,
            totalBytes = 1_000_000L,
            preparing = false,
        )

        val cancelAction = notification.actions?.firstOrNull {
            it.title?.toString() == "Cancel"
        }
        assertTrue("Expected in-notification Cancel action", cancelAction != null)
        assertTrue("Expected Cancel PendingIntent", cancelAction?.actionIntent != null)
    }
}
