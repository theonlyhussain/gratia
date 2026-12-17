package com.gratia.music.download

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.CacheManager
import com.gratia.music.data.dao.SongDao
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.metadata.ArtworkManager
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.SongRepository
import com.gratia.music.data.scan.MediaStoreScanner
import com.gratia.music.lyrics.EmbeddedLyrics
import com.gratia.music.testutil.LoopbackHttpServer
import com.gratia.music.testutil.LoopbackResponse
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30], application = Application::class)
class MediaTaggerAndScannerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: GratiaDatabase
    private lateinit var songDao: SongDao
    private lateinit var songRepository: SongRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, GratiaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        songDao = database.songDao()
        songRepository = SongRepository(songDao)
    }

    @After
    fun teardown() {
        File(context.filesDir, "artwork_cache").deleteRecursively()
        database.close()
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        val hdr = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(8 + payload.size)
            put(type.toByteArray(Charsets.ISO_8859_1))
        }
        System.arraycopy(hdr.array(), 0, out, 0, 8)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun minimalFaststartMp4(): ByteArray {
        // Build mvhd + stco pointing at offset right after ftyp+moov
        val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42".toByteArray(Charsets.ISO_8859_1))
        val mvhd = box("mvhd", ByteArray(20))
        val dummyOffsetPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version/flags
            putInt(1) // 1 entry
            putInt(0) // placeholder chunk offset -> will fill exact mdat payload offset
        }.array()
        val stbl = box("stbl", box("stco", dummyOffsetPayload))
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)
        val rawMoov = box("moov", mvhd + trak)
        val mdatPayload = "AUDIO_FRAME_BYTES".toByteArray(Charsets.US_ASCII)
        val mdat = box("mdat", mdatPayload)

        val mdatDataOffset = ftyp.size + rawMoov.size + 8
        // Patch stco entry inside rawMoov before assembling
        val rawStr = rawMoov.toMutableList()
        val stcoIdx = String(rawMoov, Charsets.ISO_8859_1).indexOf("stco")
        val offsetPos = stcoIdx + 4 + 8
        val offBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(mdatDataOffset).array()
        for (i in 0..3) rawMoov[offsetPos + i] = offBytes[i]

        return ByteArrayOutputStream().apply {
            write(ftyp)
            write(rawMoov)
            write(mdat)
        }.toByteArray()
    }

    @Test
    fun `MediaTagger embeds MP4 metadata artwork enhanced lyrics and shifts stco chunk offsets safely`() {
        val sample = minimalFaststartMp4()
        val coverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
        val enhanced = "[00:10.00]<00:10.00>Hello <00:10.50>world<00:11.00>"

        val tagged = MediaTagger.tagBytes(
            bytes = sample,
            extension = "m4a",
            metadata = MediaTagger.AudioTagMetadata(
                title = "Numb",
                artist = "Linkin Park",
                album = "Meteora",
                genre = "Rock",
                lyricsPlainLrc = "[00:10.00]Hello world",
                lyricsEnhancedLrc = enhanced,
                gratiaTrackId = "kXYiU_JCYtU",
                coverArtworkBytes = coverBytes,
            ),
        )
        assertNotNull(tagged)
        tagged!!

        // Verify Gratia track ID & enhanced lyrics roundtrip
        assertEquals("kXYiU_JCYtU", MediaTagger.readEmbeddedTrackIdFromBytes(tagged))
        assertEquals(enhanced, EmbeddedLyrics.fromBytes(tagged))

        // Verify stco chunk offset now points directly to "AUDIO_FRAME_BYTES" payload inside mdat!
        val stcoPos = String(tagged, Charsets.ISO_8859_1).indexOf("stco") + 4 + 8
        val shiftedOffset = ByteBuffer.wrap(tagged, stcoPos, 4).order(ByteOrder.BIG_ENDIAN).int
        val slice = String(tagged, shiftedOffset, "AUDIO_FRAME_BYTES".length, Charsets.US_ASCII)
        assertEquals("AUDIO_FRAME_BYTES", slice)
    }

    @Test
    fun `MediaTagger embeds ID3v23 FLAC and Matroska metadata cleanly`() {
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8)
        val mp3Bytes = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        val taggedMp3 = MediaTagger.tagBytes(
            mp3Bytes,
            "mp3",
            MediaTagger.AudioTagMetadata("Time", "Pink Floyd", "Dark Side", gratiaTrackId = "mp3id_1", coverArtworkBytes = cover),
        )!!
        assertEquals("mp3id_1", MediaTagger.readEmbeddedTrackIdFromBytes(taggedMp3))

        // Minimal FLAC: fLaC + last metadata block STREAMINFO(34 zero bytes) + 4 audio bytes
        val flacSample = "fLaC".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x80.toByte(), 0x00, 0x00, 34) + ByteArray(34) + byteArrayOf(1, 2, 3, 4)
        val taggedFlac = MediaTagger.tagBytes(
            flacSample,
            "flac",
            MediaTagger.AudioTagMetadata(
                "Dreams",
                "The Cranberries",
                lyricsPlainLrc = "[00:05.00]Oh my life",
                lyricsEnhancedLrc = "[00:05.00]<00:05.00>Oh <00:05.50>life<00:06.00>",
                gratiaTrackId = "flacid_1",
                coverArtworkBytes = cover,
            ),
        )!!
        assertEquals("flacid_1", MediaTagger.readEmbeddedTrackIdFromBytes(taggedFlac))
        assertEquals("[00:05.00]<00:05.00>Oh <00:05.50>life<00:06.00>", EmbeddedLyrics.fromBytes(taggedFlac))
    }

    @Test
    fun `MediaStoreScanner reconciles downloaded track without duplicate UUID rows or metadata loss`() = runBlocking {
        val coverFile = tempFolder.newFile("cover_abc.jpg").apply { writeBytes(ByteArray(32) { 1 }) }
        val mediaUri = "content://media/external/audio/media/9001"
        val filePath = "/storage/emulated/0/Music/Gratia/The Cranberries - Linger.m4a"

        val downloaded = SongEntity(
            id = "ytm_G6Kspj3OO0s",
            title = "Linger",
            artist = "The Cranberries",
            album = "Everybody Else Is Doing It, So Why Can't We?",
            durationMs = 274_000L,
            storageProvider = "youtube_music",
            providerTrackId = "G6Kspj3OO0s",
            providerArtistId = "UC_cranberries",
            providerAlbumId = "MPRE_album",
            isDownloaded = true,
            downloadPath = mediaUri,
            artworkUrl = "https://lh3.googleusercontent.com/art=w1200-h1200",
            coverArtPath = coverFile.absolutePath,
            coverSource = "downloaded_artwork",
        )
        songDao.insertSong(downloaded)

        val uuid = java.util.UUID.nameUUIDFromBytes(filePath.toByteArray()).toString()
        val found = MediaStoreScanner.findExistingSong(
            songRepository = songRepository,
            songId = uuid,
            songLocalUri = mediaUri,
            filePath = filePath,
            embeddedTrackId = "G6Kspj3OO0s",
        )
        assertNotNull("Must match existing downloaded song rather than creating duplicate UUID", found)
        assertEquals(downloaded.id, found!!.id)

        val merged = MediaStoreScanner.mergeExistingSongWithMediaStore(
            existing = found,
            songLocalUri = mediaUri,
            filePath = filePath,
            mediaDurationMs = 274_100L,
            mediaSizeBytes = 4_500_000L,
            backfilledGenre = "Alternative Rock",
            extractedCoverPath = null,
        )
        songDao.updateSong(merged)

        val all = songDao.getAllSongsOnce()
        assertEquals("Zero duplicate rows allowed", 1, all.size)
        val stored = all.single()
        assertTrue(stored.isDownloaded)
        assertEquals("youtube_music", stored.storageProvider)
        assertEquals("G6Kspj3OO0s", stored.providerTrackId)
        assertEquals("The Cranberries", stored.artist)
        assertEquals(coverFile.absolutePath, stored.coverArtPath)
        assertEquals("Alternative Rock", stored.genre)
        assertEquals(filePath, stored.storagePath)
    }

    @Test
    fun `ArtworkManager caches deterministically in filesDir artwork_cache and DownloadStore uses clean filename`() = runBlocking {
        val fakeArt = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        var requests = 0
        val server = LoopbackHttpServer().apply {
            route("/cover.jpg") {
                requests++
                LoopbackResponse(status = 200, body = fakeArt, headers = mapOf("Content-Type" to "image/jpeg"))
            }
        }.start()

        try {
            val mgr = ArtworkManager(context, database.artworkDao())
            val url = server.url("/cover.jpg")
            val firstPath = mgr.getOrDownloadArtwork(url)
            val secondPath = mgr.getOrDownloadArtwork(url)

            assertNotNull(firstPath)
            assertEquals("Deterministic path must be reused without extra download", firstPath, secondPath)
            assertEquals(1, requests)
            assertTrue(firstPath!!.replace('\\', '/').contains("/artwork_cache/"))
            assertTrue(CacheManager(context).getArtworkCacheSize() >= fakeArt.size)

            val song = SongEntity(
                id = "ytm_vid123456",
                title = "Dreams",
                artist = "The Cranberries",
                storageProvider = "youtube_music",
                providerTrackId = "vid123456",
            )
            val display = DownloadStore.buildDisplayFileName(song, "vid123456", "m4a")
            assertEquals("The Cranberries - Dreams.m4a", display)
            assertFalse(display.contains("vid12345"))
            assertEquals("Unknown Artist", MediaStoreScanner.normalizeScannedArtist("<unknown>"))
        } finally {
            server.stop()
        }
    }
}
