package com.gratia.music.lyrics

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.dao.LyricsDao
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.LyricsRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30], application = Application::class)
class LyricsProviderAndCacheTest {

    private lateinit var database: GratiaDatabase
    private lateinit var lyricsDao: LyricsDao

    private val sampleSong = SongEntity(
        id = "ytm_track1",
        title = "Breathe",
        artist = "The Midnight",
        album = "Nocturnal",
        durationMs = 200_000L,
        storageProvider = "youtube_music",
        providerTrackId = "track1",
    )

    private val wordTtml = """
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
            <body><div>
                <p begin="00:00:10.000" end="00:00:12.000">
                    <span begin="00:00:10.000" end="00:00:11.000">Word </span>
                    <span begin="00:00:11.000" end="00:00:12.000">synced</span>
                </p>
            </div></body>
        </tt>
    """.trimIndent()

    private val validLrc = "[00:10.00] Line synced from LRCLIB\n[00:15.00] Second line"

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GratiaDatabase::class.java,
        ).allowMainThreadQueries().build()
        lyricsDao = database.lyricsDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun `word-to-word provider wins over line-to-line LRCLIB`() = runBlocking {
        val wordProvider = LrcRedProvider(baseUrl = "https://lrc.red/") { url ->
            when {
                url.contains("search.json") -> """{"hits":[{"isrc":"USUG12400001","title":"Breathe","artist":"The Midnight","duration":200.0}]}"""
                url.endsWith("/s/USUG12400001.ttml") -> wordTtml
                else -> null
            }
        }
        val lrclibProvider = LRCLIBProvider(baseUrl = "https://lrclib.net/") { url ->
            if (url.contains("api/get")) {
                """{"trackName":"Breathe","artistName":"The Midnight","duration":200.0,"syncedLyrics":"$validLrc"}"""
            } else null
        }

        val repo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(lrclibProvider, wordProvider), // Intentionally reversed registration order
            onlineChecker = { true },
            lyricsPlusEnabledChecker = { false },
        )

        val fetched = repo.getLyrics(sampleSong)
        assertNotNull(fetched)
        assertEquals("lrc.red", fetched!!.providerName)
        assertTrue(fetched.isWordLevel)
        assertTrue(LyricsParser.parse(fetched.text) is LyricsDocument.WordSynced)
    }

    @Test
    fun `LRCLIB wins when word-synced providers return invalid, empty, or wrong results`() = runBlocking {
        val brokenWordProvider = object : LyricsProvider {
            override val name = "lrc.red"
            override suspend fun fetchLyrics(
                title: String,
                artist: String,
                album: String?,
                durationMs: Long?,
                videoId: String?,
            ): LyricsResult = LyricsResult(
                text = """{"status":"broken_raw_json","error":true}""",
                syncLevel = SyncLevel.SYLLABLE,
                providerName = name,
                matchConfidence = 99,
                durationDifferenceMs = 0L,
            )
        }
        val timingOutProvider = object : LyricsProvider {
            override val name = "BiniLyrics"
            override suspend fun fetchLyrics(
                title: String,
                artist: String,
                album: String?,
                durationMs: Long?,
                videoId: String?,
            ): LyricsResult? {
                delay(5_000L)
                return null
            }
        }
        val lrclibProvider = LRCLIBProvider(baseUrl = "https://lrclib.net/") { url ->
            if (url.contains("api/get")) {
                """{"trackName":"Breathe","artistName":"The Midnight","duration":200.0,"syncedLyrics":"[00:10.00] Safe LRCLIB line"}"""
            } else null
        }

        val repo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(timingOutProvider, brokenWordProvider, lrclibProvider),
            onlineChecker = { true },
            lyricsPlusEnabledChecker = { false },
            raceTimeoutMs = 1500L,
            perProviderTimeoutMs = 600L,
        )

        val fetched = repo.getLyrics(sampleSong)
        assertNotNull(fetched)
        assertEquals("LRCLIB", fetched!!.providerName)
        assertFalse(fetched.isWordLevel)
        assertTrue(LyricsParser.parse(fetched.text) is LyricsDocument.LineSynced)
    }

    @Test
    fun `LRCLIB rejects search index 0 mismatch and selects valid matching candidate`() = runBlocking {
        val lrclib = LRCLIBProvider(baseUrl = "https://lrclib.net/") { url ->
            when {
                url.contains("api/get") -> null
                url.contains("api/search") -> """
                    [
                      {
                        "trackName": "Breathe (Live Acoustic)",
                        "artistName": "Wrong Artist",
                        "duration": 200.0,
                        "syncedLyrics": "[00:05.00] Wrong lyrics"
                      },
                      {
                        "trackName": "Breathe",
                        "artistName": "The Midnight",
                        "duration": 240.0,
                        "syncedLyrics": "[00:05.00] Wrong duration"
                      },
                      {
                        "trackName": "Breathe",
                        "artistName": "The Midnight",
                        "duration": 200.0,
                        "syncedLyrics": "[00:12.00] Exact right LRCLIB lyrics"
                      }
                    ]
                """.trimIndent()
                else -> null
            }
        }

        val hit = lrclib.fetchLyrics("Breathe", "The Midnight", null, 200_000L, null)
        assertNotNull(hit)
        assertTrue(hit!!.text.contains("Exact right LRCLIB lyrics"))
        assertEquals(0L, hit.durationDifferenceMs)
    }

    @Test
    fun `invalid legacy Lyrically or raw JSON automatic cache is repaired while manual and valid LRCLIB are preserved`() = runBlocking {
        // 1. Legacy corrupt Lyrically entry for song 1
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = sampleSong.id,
                text = """{"lrc":{"lyric":""},"status":"error"}""",
                isSynced = true,
                provider = "automatic",
                providerName = "Lyrically",
            ),
        )

        // 2. Valid LRCLIB entry for song 2 — MUST be untouched and offline-available!
        val song2 = sampleSong.copy(id = "song2", title = "Sunset", artist = "The Midnight")
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = song2.id,
                text = validLrc,
                isSynced = true,
                provider = "automatic",
                providerName = "LRCLIB",
            ),
        )

        // 3. Manual lyrics for song 3 — MUST never be overwritten even when automatic fails or forceRefresh = true!
        val song3 = sampleSong.copy(id = "song3", title = "Vampires", artist = "The Midnight")
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = song3.id,
                text = "[00:04.00] Custom user lyrics",
                isSynced = true,
                provider = "manual",
                isManuallyEdited = true,
                isActiveOverride = true,
            ),
        )

        val networkHits = AtomicInteger(0)
        val lrclib = LRCLIBProvider(baseUrl = "https://lrclib.net/") {
            networkHits.incrementAndGet()
            """{"trackName":"Breathe","artistName":"The Midnight","duration":200.0,"syncedLyrics":"[00:10.00] Repaired clean lyrics"}"""
        }

        // Verify getLyricsOnce never leaks corrupt raw JSON
        val onlineRepo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(lrclib),
            onlineChecker = { true },
            lyricsPlusEnabledChecker = { false },
        )
        assertNull(onlineRepo.getLyricsOnce(sampleSong.id))

        // Fetching online repairs song 1 seamlessly
        val repaired = onlineRepo.getLyrics(sampleSong)
        assertNotNull(repaired)
        assertEquals("LRCLIB", repaired!!.providerName)
        assertTrue(repaired.text.contains("Repaired clean lyrics"))

        // Song 2 valid LRCLIB cache works offline with ZERO network calls
        val offlineRepo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(lrclib),
            onlineChecker = { false },
            lyricsPlusEnabledChecker = { false },
        )
        val cachedSong2 = offlineRepo.getLyrics(song2)
        assertNotNull(cachedSong2)
        assertEquals("LRCLIB", cachedSong2!!.providerName)
        assertTrue(cachedSong2.text.contains("Line synced from LRCLIB"))

        // Song 3 manual lyrics survive forceRefresh = true cleanly
        val callsBeforeForce = networkHits.get()
        val manualSong3 = onlineRepo.getLyrics(song3, forceRefresh = true)
        assertNotNull(manualSong3)
        assertEquals("manual", manualSong3!!.provider)
        assertTrue(manualSong3.text.contains("Custom user lyrics"))
        assertEquals(callsBeforeForce, networkHits.get())
    }

    @Test
    fun `LyricsManager prevents stale lyrics when switching tracks and keeps valid cached lyrics on failed refresh`() = runBlocking {
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = sampleSong.id,
                text = validLrc,
                isSynced = true,
                provider = "automatic",
                providerName = "LRCLIB",
            ),
        )

        val songFlow = MutableStateFlow<SongEntity?>(sampleSong)
        val queueFlow = MutableStateFlow(listOf(sampleSong))

        var shouldFail = true
        val flakyProvider = object : LyricsProvider {
            override val name = "lrc.red"
            override suspend fun fetchLyrics(
                title: String,
                artist: String,
                album: String?,
                durationMs: Long?,
                videoId: String?,
            ): LyricsResult? {
                delay(150)
                return if (shouldFail) null else LyricsResult(wordTtml, SyncLevel.SYLLABLE, name, 95, 0L)
            }
        }

        val repo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(flakyProvider),
            onlineChecker = { true },
            lyricsPlusEnabledChecker = { false },
        )

        val dispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        val manager = LyricsManager(
            currentSongFlow = songFlow,
            queueFlow = queueFlow,
            lyricsRepository = repo,
            mainDispatcher = dispatcher,
            ioDispatcher = dispatcher,
        )

        // Valid cached lyrics for song 1 appear and remain preserved even after refresh fails
        manager.refreshLyrics()
        delay(250)
        assertNotNull(manager.currentLyrics.value)
        assertEquals(sampleSong.id, manager.currentLyrics.value?.songId)

        // Switching to a second song with no lyrics clears song 1's lyrics immediately (no stale flash)
        shouldFail = true
        val secondSong = sampleSong.copy(id = "song_other", title = "NoLyricsTrack")
        songFlow.value = secondSong
        assertTrue(
            manager.currentLyrics.value == null || manager.currentLyrics.value?.songId == secondSong.id,
        )
        delay(250)
        assertNull(manager.currentLyrics.value)
    }
}
