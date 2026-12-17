package com.gratia.music.download

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.local.LocalAudioAvailability
import com.gratia.music.data.model.SongEntity
import com.gratia.music.player.RestorableSource
import com.gratia.music.player.restorableSourceOf
import com.gratia.music.testutil.LoopbackHttpServer
import com.gratia.music.testutil.LoopbackResponse
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30], application = Application::class)
class DownloadPipelineEndToEndTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: GratiaDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            GratiaDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun teardown() {
        DownloadStore.internalDownloadsDir(context).deleteRecursively()
        database.close()
    }

    @Test
    fun `display filename sanitization removes illegal filesystem characters safely`() {
        val song = SongEntity(
            id = "ytm_abc123456",
            title = "Dreams / Live: 1994?",
            artist = "The Cranberries <UK>*",
            storageProvider = "youtube_music",
            providerTrackId = "abc123456",
        )
        val name = DownloadStore.buildDisplayFileName(song, "abc123456", "m4a")
        assertFalse(name.contains('/'))
        assertFalse(name.contains(':'))
        assertFalse(name.contains('?'))
        assertFalse(name.contains('<'))
        assertFalse(name.contains('>'))
        assertFalse(name.contains('*'))
        assertTrue(name.endsWith(".m4a"))
        assertTrue(name.contains("The Cranberries"))
    }

    @Test
    fun `storage headroom check enforces 8MB buffer for known lengths and 16MB for unknown`() {
        val eightMb = 8L * 1024 * 1024
        val sixteenMb = 16L * 1024 * 1024
        assertFalse(DownloadStore.hasEnoughFreeSpace(availableBytes = eightMb + 1000L, expectedBytes = 2048L))
        assertTrue(DownloadStore.hasEnoughFreeSpace(availableBytes = eightMb + 4096L, expectedBytes = 4096L))
        assertFalse(DownloadStore.hasEnoughFreeSpace(availableBytes = sixteenMb - 1L, expectedBytes = null))
        assertTrue(DownloadStore.hasEnoughFreeSpace(availableBytes = sixteenMb, expectedBytes = null))
    }

    @Test
    fun `transfer engine fails fast without writing files when free space is insufficient`() = runBlocking {
        val downloadsDir = tempFolder.newFolder("no_space")
        val finalFile = File(downloadsDir, "track.m4a")
        val engine = DownloadTransferEngine(
            headerProvider = { emptyMap() },
            freeSpaceChecker = { _, _ -> false },
        )

        val res = engine.transfer(
            key = "low_space",
            initialUrl = "http://127.0.0.1:9/unused.m4a?clen=10240",
            downloadsDir = downloadsDir,
            finalFile = finalFile,
            declaredTotalBytes = 10_240L,
        )

        assertTrue(res is DownloadTransferEngine.TransferResult.PermanentFailure)
        assertTrue((res as DownloadTransferEngine.TransferResult.PermanentFailure).message.contains("storage", ignoreCase = true))
        assertFalse(finalFile.exists())
        assertFalse(File(downloadsDir, "low_space.part").exists())
    }

    @Test
    fun `transfer engine rejects html payload even when response claims audio mime type`() = runBlocking {
        val server = LoopbackHttpServer().apply {
            route("/spoofed.m4a") {
                LoopbackResponse(
                    status = 200,
                    body = "  <!DOCTYPE html><html><body>blocked</body></html>".toByteArray(),
                    headers = mapOf("Content-Type" to "audio/mp4"),
                )
            }
        }.start()

        try {
            val downloadsDir = tempFolder.newFolder("spoofed")
            val finalFile = File(downloadsDir, "bad_spoof.m4a")
            val engine = DownloadTransferEngine(
                headerProvider = { emptyMap() },
                freeSpaceChecker = { _, _ -> true },
            )
            val res = engine.transfer(
                key = "bad_spoof",
                initialUrl = server.url("/spoofed.m4a"),
                downloadsDir = downloadsDir,
                finalFile = finalFile,
            )
            assertTrue(res is DownloadTransferEngine.TransferResult.PermanentFailure)
            assertFalse(finalFile.exists())
            assertFalse(File(downloadsDir, "bad_spoof.part").exists())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `finalized download reconciles across restart and clears missing files`() = runBlocking {
        val staging = DownloadStore.stagingDir(context)
        val stageFile = File(staging, "track99.stage").apply {
            writeBytes(ByteArray(8192) { (it % 127).toByte() })
        }

        val song = SongEntity(
            id = "ytm_track99",
            title = "Zombie",
            artist = "The Cranberries",
            storageProvider = "youtube_music",
            providerTrackId = "track99",
            artworkUrl = "https://example.com/art.jpg",
        )
        database.songDao().insertSong(song)

        val finalized = DownloadStore.finalizeDownloadedAudio(
            context = context,
            song = song,
            key = "track99",
            stagedFile = stageFile,
            extension = "webm", // exercises internal persistent storage path reliably in Robolectric
            mimeType = "audio/webm",
        )
        assertTrue(finalized.fileSizeBytes == 8192L)
        database.songDao().markDownloadComplete(
            id = song.id,
            downloadPath = finalized.location,
            fileSizeBytes = finalized.fileSizeBytes,
            format = "opus",
            bitrate = 160,
        )

        // Simulate fresh process startup with empty DownloadStateHolder
        val holder = DownloadStateHolder()
        val persisted = database.songDao().getSongById(song.id)!!
        assertTrue(LocalAudioAvailability.isAudioPlayableOffline(persisted, context))
        assertTrue(
            restorableSourceOf(
                song = persisted,
                localUriUsable = false,
                downloadFileExists = LocalAudioAvailability.isDownloadLocationReadable(context, persisted.downloadPath),
            ) is RestorableSource.OnDevice
        )

        // Create orphaned old partial + active partial
        val oldOrphan = File(staging, "orphan_old.part").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(System.currentTimeMillis() - 48L * 60 * 60 * 1000)
        }
        val activePartial = File(staging, "active_dl.part").apply {
            writeBytes(byteArrayOf(4, 5, 6))
            setLastModified(System.currentTimeMillis() - 48L * 60 * 60 * 1000)
        }

        DownloadStore.reconcileWithStorage(
            context = context,
            songDao = database.songDao(),
            stateHolder = holder,
            activeWorkKeys = setOf("active_dl"),
        )

        assertEquals(DownloadState.Downloaded, holder.stateFor(persisted.downloadKey()))
        assertFalse(oldOrphan.exists())
        assertTrue(activePartial.exists())

        // Externally delete the downloaded file -> reconcile must detect missing file & reset state
        DownloadStore.removeStoredAudio(context, persisted.downloadPath)
        DownloadStore.reconcileWithStorage(
            context = context,
            songDao = database.songDao(),
            stateHolder = holder,
        )

        val reconciled = database.songDao().getSongById(song.id)!!
        assertFalse(reconciled.isDownloaded)
        assertEquals(null, reconciled.downloadPath)
        assertEquals(DownloadState.NotDownloaded, holder.stateFor(reconciled.downloadKey()))
        assertFalse(LocalAudioAvailability.isAudioPlayableOffline(reconciled, context))
    }
}
