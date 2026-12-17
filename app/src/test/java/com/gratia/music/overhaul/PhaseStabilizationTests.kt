package com.gratia.music.overhaul

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.SongActionRules
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.SongMembershipState
import com.gratia.music.data.repository.LyricsRepository
import com.gratia.music.data.repository.TrackCreditsRepository
import com.gratia.music.download.MediaTagger
import com.gratia.music.lyrics.LyricsManager
import com.gratia.music.lyrics.LyricsProvider
import com.gratia.music.lyrics.LyricsResult
import com.gratia.music.lyrics.SyncLevel
import com.gratia.music.ui.Screen
import com.gratia.music.ui.components.CreditPerson
import com.gratia.music.ui.components.CreditsSheet
import com.gratia.music.ui.components.GratiaNavigationBar
import com.gratia.music.ui.components.SongInfoDialog
import com.gratia.music.ui.components.SongMenuSheet
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class PhaseStabilizationTests {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: GratiaDatabase
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, GratiaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ── Phase 3: Navigation Bar Touch-Through Guard ──────────────────────────

    @Test
    fun `GratiaNavigationBar absorbs taps in gaps between tabs so background does not fire`() {
        var backgroundClicks = 0
        var selected: Screen = Screen.Home

        compose.setContent {
            GratiaTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("nav_test_root")
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { backgroundClicks++ }
                    )
                    GratiaNavigationBar(
                        items = listOf(Screen.Home, Screen.Search),
                        selectedIndex = if (selected == Screen.Home) 0 else 1,
                        onItemSelected = { selected = it },
                    )
                }
            }
        }

        // Tap dead-center gap inside the pill between Home (left) and Search (right)
        compose.onNodeWithContentDescription("Home").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search").performClick()
        assertEquals(Screen.Search, selected)
        assertEquals(0, backgroundClicks)

        // Tap inside pill center between Home & Search bounds -> background must stay untouched
        val homeBounds = compose.onNodeWithContentDescription("Home").fetchSemanticsNode().boundsInRoot
        val searchBounds = compose.onNodeWithContentDescription("Search").fetchSemanticsNode().boundsInRoot
        val gapCenter = Offset(
            x = (homeBounds.right + searchBounds.left) / 2f,
            y = (homeBounds.top + homeBounds.bottom) / 2f,
        )
        compose.onNodeWithTag("nav_test_root").performTouchInput {
            click(gapCenter)
        }
        assertEquals("Gap tap inside nav pill must not trigger background", 0, backgroundClicks)
        // Selected tab also must not change from tapping dead space between icons
        assertEquals(Screen.Search, selected)
    }

    // ── Phase 5: Honest Duration Info & DB Duration Backfill ─────────────────

    @Test
    fun `SongInfoDialog hides duration row when unknown and shows live duration override when available`() {
        val trackUnknownDuration = SongEntity(
            id = "song_dur_0",
            title = "Mystery Track",
            artist = "The Cranberries",
            album = "Unknown",
            durationMs = 0L,
            storageProvider = "youtube_music",
        )

        compose.setContent {
            GratiaTheme {
                SongInfoDialog(
                    song = trackUnknownDuration,
                    durationMsOverride = null,
                    onDismiss = {},
                )
            }
        }
        assertTrue(compose.onAllNodesWithText("Duration").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("0:00").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `SongInfoDialog displays resolved player duration override cleanly`() {
        val track = SongEntity(
            id = "song_dur_live",
            title = "Dreams",
            artist = "The Cranberries",
            durationMs = 0L,
            storageProvider = "youtube_music",
        )

        compose.setContent {
            GratiaTheme {
                SongInfoDialog(
                    song = track,
                    durationMsOverride = 215_000L,
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Duration").assertIsDisplayed()
        compose.onNodeWithText("3:35").assertIsDisplayed()
    }

    @Test
    fun `SongDao updateDurationMsIfMissing populates missing duration without overwriting valid duration`() = runBlocking {
        val dao = db.songDao()
        dao.insertSong(
            SongEntity(
                id = "missing_dur",
                title = "Track A",
                artist = "Artist A",
                durationMs = 0L,
            )
        )
        dao.insertSong(
            SongEntity(
                id = "known_dur",
                title = "Track B",
                artist = "Artist B",
                durationMs = 198_000L,
            )
        )

        dao.updateDurationMsIfMissing("missing_dur", 243_000L)
        dao.updateDurationMsIfMissing("known_dur", 310_000L)

        assertEquals(243_000L, dao.getSongById("missing_dur")?.durationMs)
        assertEquals(198_000L, dao.getSongById("known_dur")?.durationMs)
    }

    // ── Phase 6: Embedded Tag Credits + Credits.fm Validation + CreditsSheet ─

    @Test
    fun `MediaTagger reads ISRC and canonical contributor credits from ID3v2 and FLAC Vorbis tags`() {
        val mp3Bytes = buildTestId3v23(
            frames = listOf(
                "TCOM" to ("\u0000Noel Hogan\u0000").toByteArray(Charsets.ISO_8859_1),
                "TEXT" to ("\u0000Dolores O'Riordan\u0000").toByteArray(Charsets.ISO_8859_1),
                "TSRC" to ("\u0000USIR29400109\u0000").toByteArray(Charsets.ISO_8859_1),
                "TXXX" to ("\u0000PRODUCER\u0000Stephen Street").toByteArray(Charsets.ISO_8859_1),
            )
        )
        val mp3File = File(context.cacheDir, "credits_test.mp3").apply { writeBytes(mp3Bytes) }
        try {
            val parsed = MediaTagger.readEmbeddedCredits(mp3File)
            assertEquals("USIR29400109", parsed.isrc)
            val byRole = parsed.contributors.flatMap { (name, roles) -> roles.map { it to name } }
            assertTrue(byRole.contains("Composer" to "Noel Hogan"))
            assertTrue(byRole.contains("Lyrics" to "Dolores O'Riordan"))
            assertTrue(byRole.contains("Producer" to "Stephen Street"))
        } finally {
            mp3File.delete()
        }

        val flacBytes = buildTestFlacWithVorbis(
            comments = listOf(
                "ISRC=GBAYE0601498",
                "COMPOSER=Jonny Greenwood",
                "LYRICIST=Thom Yorke",
                "MASTERING ENGINEER=Bob Ludwig",
            )
        )
        val flacFile = File(context.cacheDir, "credits_test.flac").apply { writeBytes(flacBytes) }
        try {
            val parsed = MediaTagger.readEmbeddedCredits(flacFile)
            assertEquals("GBAYE0601498", parsed.isrc)
            val byRole = parsed.contributors.flatMap { (name, roles) -> roles.map { it to name } }
            assertTrue(byRole.contains("Composer" to "Jonny Greenwood"))
            assertTrue(byRole.contains("Lyrics" to "Thom Yorke"))
            assertTrue(byRole.contains("Mastering Engineer" to "Bob Ludwig"))
        } finally {
            flacFile.delete()
        }
    }

    @Test
    fun `TrackCreditsRepository parses Credits fm payload cleanly and rejects version mismatched search matches`() {
        val samplePayload = """
            {
              "isrc": "USIR29400109",
              "songwriters": [
                {"name": "Dolores O'Riordan", "role": "ComposerLyricist"},
                {"name": "Noel Hogan", "role": "Composer"},
                {"name": "DOLORES O'RIORDAN", "role": "Lyricist"}
              ],
              "performers": [
                {"name": "Dolores O'Riordan", "role": "Vocals", "credit_type": "performer", "attributes": ["lead"]},
                {"name": "Stephen Street", "role": "Producer", "credit_type": "production"},
                {"name": "Stephen Street", "role": "Mixing Engineer", "credit_type": "production"}
              ]
            }
        """.trimIndent()

        val bundle = TrackCreditsRepository.parseCreditsFmIsrcPayload(samplePayload)
        assertEquals("USIR29400109", bundle.isrc)
        assertEquals(listOf("Credits.fm"), bundle.sources)
        assertFalse(bundle.contributors.any { it.role.contains("Main Artist", ignoreCase = true) })

        val dolores = bundle.contributors.firstOrNull { it.name.contains("Dolores", ignoreCase = true) }
        assertNotNull(dolores)
        assertTrue(dolores!!.role.contains("Performers"))
        assertTrue(dolores.role.contains("Composer"))
        assertTrue(dolores.role.contains("Lyrics"))
        // Deduplicated by canonical person key (DOLORES O'RIORDAN merged into Dolores O'Riordan)
        assertEquals(1, bundle.contributors.count { it.name.equals("Dolores O'Riordan", ignoreCase = true) })

        val stephen = bundle.contributors.firstOrNull { it.name == "Stephen Street" }
        assertNotNull(stephen)
        assertTrue(stephen!!.role.contains("Producer"))
        assertTrue(stephen.role.contains("Mixing Engineer"))

        // Version qualifier safety on Credits.fm search candidate list
        val remixFirstSearch = """
            {
              "recordings": {
                "items": [
                  {"isrc": "US9990000001", "title": "Zombie ( Club Remix )", "artist_names": ["The Cranberries"]},
                  {"isrc": "USIR29400109", "title": "Zombie", "artist_names": ["The Cranberries"]}
                ]
              }
            }
        """.trimIndent()
        val matchedStudio = TrackCreditsRepository.parseMatchedCreditsFmSearchIsrc(
            jsonText = remixFirstSearch,
            targetTitle = "Zombie",
            targetArtist = "The Cranberries",
        )
        assertEquals("USIR29400109", matchedStudio)

        val liveOnlySearch = """
            {
              "recordings": {
                "items": [
                  {"isrc": "US9990000002", "title": "Zombie (Live in Paris 1999)", "artist_names": ["The Cranberries"]}
                ]
              }
            }
        """.trimIndent()
        val rejectedLive = TrackCreditsRepository.parseMatchedCreditsFmSearchIsrc(
            jsonText = liveOnlySearch,
            targetTitle = "Zombie",
            targetArtist = "The Cranberries",
        )
        assertNull("Studio track must not accept live version recording ISRC", rejectedLive)
    }

    @Test
    fun `CreditsSheet displays grouped canonical sections and CC BY 4 0 attribution without empty labels`() {
        compose.setContent {
            GratiaTheme {
                CreditsSheet(
                    credits = listOf(
                        CreditPerson("Dolores O'Riordan", listOf("Performers", "Lyrics")),
                        CreditPerson("Stephen Street", listOf("Producer")),
                    ),
                    sources = listOf("Credits.fm"),
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Performers").assertIsDisplayed()
        compose.onNodeWithText("Lyrics").assertIsDisplayed()
        compose.onNodeWithText("Producer").assertIsDisplayed()
        assertEquals(2, compose.onAllNodesWithText("Dolores O'Riordan").fetchSemanticsNodes().size)
        compose.onNodeWithText("Stephen Street").assertIsDisplayed()
        compose.onNodeWithText("Source: Credits.fm (CC-BY-4.0)").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Main Artist").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Mastering Engineer").fetchSemanticsNodes().isEmpty())
    }

    // ── Phase 7: Manual Refresh Lyrics + Word Preservation + Menu Spinner ────

    @Test
    fun `refreshLyricsExplicit upgrades line cache preserves manual override prevents downgrade and guards concurrency`() = runBlocking {
        val lyricsDao = db.lyricsDao()
        val song = SongEntity(
            id = "lyrics_song_1",
            title = "Linger",
            artist = "The Cranberries",
            durationMs = 274_000L,
            storageProvider = "youtube_music",
        )

        val lineLrc = """
            [00:05.00] If you, if you could return
            [00:12.00] Do not let it burn
            [00:20.00] Do not let it fade
            [00:28.00] I am sure I am not being rude
        """.trimIndent()
        val wordEnhancedLrc = """
            [00:05.00] <00:05.00>If <00:05.50>you <00:06.10>could <00:07.00>return
            [00:12.00] <00:12.00>Do <00:12.40>not <00:12.80>let <00:13.20>it <00:13.80>burn
            [00:20.00] <00:20.00>Do <00:20.40>not <00:20.80>let <00:21.20>it <00:21.80>fade
            [00:28.00] <00:28.00>I <00:28.30>am <00:28.70>sure
        """.trimIndent()

        var nextResult: LyricsResult? = LyricsResult(
            text = wordEnhancedLrc,
            syncLevel = SyncLevel.WORD,
            providerName = "BetterLyrics",
            matchConfidence = 95,
            durationDifferenceMs = 500L,
        )
        var isOnline = true
        val fakeProvider = object : LyricsProvider {
            override val name: String = "BetterLyrics"
            override suspend fun fetchLyrics(
                title: String,
                artist: String,
                album: String?,
                durationMs: Long?,
                videoId: String?,
            ): LyricsResult? = nextResult
        }
        val repo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(fakeProvider),
            onlineChecker = { isOnline },
            lyricsPlusEnabledChecker = { false },
        )

        // Seed stale/line automatic cache with non-zero user offset (-350 ms)
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = song.id,
                text = lineLrc,
                isSynced = true,
                provider = "automatic",
                providerName = "LRCLIB",
                offsetMs = -350L,
                isWordLevel = false,
                pipelineVersion = LyricsEntity.CURRENT_PIPELINE_VERSION,
            )
        )

        // 1. Offline returns Offline without touching cache
        isOnline = false
        assertTrue(repo.refreshLyricsExplicit(song) is LyricsRepository.ExplicitRefreshOutcome.Offline)
        isOnline = true

        // 2. Online upgrades line-synced cache to word-synced, keeping offsetMs (-350L) and provenance
        val upgraded = repo.refreshLyricsExplicit(song)
        assertTrue("Expected Updated, got $upgraded", upgraded is LyricsRepository.ExplicitRefreshOutcome.Updated)
        val afterUpgrade = (upgraded as LyricsRepository.ExplicitRefreshOutcome.Updated).lyrics
        assertTrue(afterUpgrade.isWordLevel)
        assertEquals("BetterLyrics", afterUpgrade.providerName)
        assertEquals(-350L, afterUpgrade.offsetMs)

        // 3. Never downgrade word-synced cache back to line-only result
        nextResult = LyricsResult(
            text = lineLrc,
            syncLevel = SyncLevel.LINE,
            providerName = "LRCLIB",
            matchConfidence = 90,
            durationDifferenceMs = 500L,
        )
        val downgradeCheck = repo.refreshLyricsExplicit(song)
        assertTrue(downgradeCheck is LyricsRepository.ExplicitRefreshOutcome.NoNewLyricsFound)
        val persistedAuto = lyricsDao.getLyricsForSong(song.id).first { it.provider == "automatic" }
        assertTrue("Word-synced cache must not be downgraded", persistedAuto.isWordLevel)

        // 4. Manual active override wins unconditionally
        repo.saveManualLyrics(song.id, "[00:05.00] User custom lyrics\n[00:15.00] Second line", isActive = true)
        val manualOutcome = repo.refreshLyricsExplicit(song)
        assertTrue(manualOutcome is LyricsRepository.ExplicitRefreshOutcome.ManualOverrideActive)

        // 5. Concurrent refresh double-tap in LyricsManager returns InProgress
        val gate = CompletableDeferred<Unit>()
        val blockingProvider = object : LyricsProvider {
            override val name: String = "BetterLyrics"
            override suspend fun fetchLyrics(
                title: String,
                artist: String,
                album: String?,
                durationMs: Long?,
                videoId: String?,
            ): LyricsResult? {
                gate.await()
                return nextResult
            }
        }
        val song2 = song.copy(id = "lyrics_song_2")
        val gatedRepo = LyricsRepository(
            lyricsDao = lyricsDao,
            providers = listOf(blockingProvider),
            onlineChecker = { true },
            lyricsPlusEnabledChecker = { false },
        )
        val manager = LyricsManager(
            currentSongFlow = MutableStateFlow(song2),
            queueFlow = MutableStateFlow(listOf(song2)),
            lyricsRepository = gatedRepo,
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val firstJob = async { manager.refreshLyricsExplicit() }
        // Yield until gate is reached and _isRefreshing becomes true
        kotlinx.coroutines.withTimeout(5_000L) {
            while (!manager.isRefreshing.value) {
                kotlinx.coroutines.delay(5)
            }
        }
        val concurrentSecond = manager.refreshLyricsExplicit()
        assertEquals(LyricsManager.ExplicitRefreshResult.InProgress, concurrentSecond)
        gate.complete(Unit)
        firstJob.await()
        assertFalse(manager.isRefreshing.value)
    }

    // ── Phase 8: SongActionRules + SongMenuSheet Library / Refresh UI ────────

    @Test
    fun `SongActionRules separates unsaved online streams from saved local and downloaded library entries`() {
        val online = SongEntity(
            id = "ytm_abc123",
            title = "Ode To My Family",
            artist = "The Cranberries",
            storageProvider = "youtube_music",
            providerTrackId = "abc123",
            isDownloaded = false,
            isFavorite = false,
        )
        val unsavedPolicy = SongActionRules.menuPolicy(online, emptySet())
        assertEquals(SongMembershipState.UNSAVED_ONLINE_STREAM, unsavedPolicy.membership)
        assertTrue(unsavedPolicy.showAddToLibrary)
        assertFalse(unsavedPolicy.showLibraryRemoval)

        val savedPolicy = SongActionRules.menuPolicy(online, setOf(online.id))
        assertEquals(SongMembershipState.SAVED_ONLINE_SONG, savedPolicy.membership)
        assertFalse(savedPolicy.showAddToLibrary)
        assertTrue(savedPolicy.showLibraryRemoval)
        assertEquals("Remove from Library", savedPolicy.libraryRemovalLabel)

        val downloadedPolicy = SongActionRules.menuPolicy(online.copy(isDownloaded = true), setOf(online.id))
        assertEquals(SongMembershipState.DOWNLOADED_OFFLINE_SONG, downloadedPolicy.membership)
        assertTrue(downloadedPolicy.showLibraryRemoval)
        assertTrue(downloadedPolicy.removalConfirmBody.contains("Remove download"))

        val local = SongEntity(
            id = "local_1",
            title = "Local Song",
            artist = "Local Artist",
            storageProvider = "local",
            localUri = "content://media/external/audio/media/42",
        )
        val localPolicy = SongActionRules.menuPolicy(local, setOf(local.id))
        assertEquals(SongMembershipState.LOCAL_LIBRARY_SONG, localPolicy.membership)
        assertTrue(localPolicy.removalConfirmBody.contains("local audio file will not be deleted"))
    }

    @Test
    fun `SongMenuSheet displays Refresh Lyrics spinner and respects Add vs Remove from Library policies`() {
        val onlineSong = SongEntity(
            id = "ytm_menu_1",
            title = "Animal Instinct",
            artist = "The Cranberries",
            storageProvider = "youtube_music",
            providerTrackId = "menu_1",
        )
        var refreshTapped = 0
        var addTapped = 0

        compose.setContent {
            GratiaTheme {
                SongMenuSheet(
                    song = onlineSong,
                    hasLyrics = true,
                    isRefreshingLyrics = false,
                    onRefreshLyrics = { refreshTapped++ },
                    onAddToLibrary = { addTapped++ },
                    onDelete = null,
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Player Controls").performTouchInput { swipeUp() }
        compose.onNodeWithText("Refresh Lyrics").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Refresh Lyrics").performClick()
        assertEquals(1, refreshTapped)

        compose.onNodeWithText("Add to Library").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Add to Library").performClick()
        assertEquals(1, addTapped)
        assertTrue(compose.onAllNodesWithText("Delete from Library").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `SongMenuSheet shows active refreshing state and Remove from Library for saved song`() {
        val savedSong = SongEntity(
            id = "ytm_menu_saved",
            title = "Linger",
            artist = "The Cranberries",
            storageProvider = "youtube_music",
            providerTrackId = "menu_2",
        )
        var deleteTapped = 0

        compose.setContent {
            GratiaTheme {
                SongMenuSheet(
                    song = savedSong,
                    hasLyrics = true,
                    isRefreshingLyrics = true,
                    onRefreshLyrics = {},
                    onAddToLibrary = null,
                    deleteLabel = "Remove from Library",
                    onDelete = { deleteTapped++ },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Player Controls").performTouchInput { swipeUp() }
        compose.onNodeWithText("Refreshing lyrics…").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remove from Library").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remove from Library").performClick()
        assertEquals(1, deleteTapped)
        assertTrue(compose.onAllNodesWithText("Add to Library").fetchSemanticsNodes().isEmpty())
    }

    // ── Synthetic Container Builders ─────────────────────────────────────────

    private fun buildTestId3v23(frames: List<Pair<String, ByteArray>>): ByteArray {
        val frameBytes = ByteArrayOutputStream()
        for ((id, payload) in frames) {
            frameBytes.write(id.toByteArray(Charsets.US_ASCII))
            frameBytes.write(
                ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.size).array()
            )
            frameBytes.write(byteArrayOf(0, 0))
            frameBytes.write(payload)
        }
        val body = frameBytes.toByteArray()
        val tagSize = body.size
        val syncSafe = byteArrayOf(
            ((tagSize shr 21) and 0x7F).toByte(),
            ((tagSize shr 14) and 0x7F).toByte(),
            ((tagSize shr 7) and 0x7F).toByte(),
            (tagSize and 0x7F).toByte(),
        )
        return ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(3, 0, 0))
            write(syncSafe)
            write(body)
        }.toByteArray()
    }

    private fun buildTestFlacWithVorbis(comments: List<String>): ByteArray {
        val vorbis = ByteArrayOutputStream()
        fun writeLe32(v: Int) {
            vorbis.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        val vendor = "GratiaTest".toByteArray(Charsets.UTF_8)
        writeLe32(vendor.size)
        vorbis.write(vendor)
        writeLe32(comments.size)
        for (c in comments) {
            val cb = c.toByteArray(Charsets.UTF_8)
            writeLe32(cb.size)
            vorbis.write(cb)
        }
        val vorbisBytes = vorbis.toByteArray()
        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            // STREAMINFO block (type 0, not last, 34 bytes)
            write(byteArrayOf(0x00, 0x00, 0x00, 34))
            write(ByteArray(34))
            // VORBIS_COMMENT block (type 4, last = 0x84)
            write(byteArrayOf(0x84.toByte(), ((vorbisBytes.size shr 16) and 0xFF).toByte(), ((vorbisBytes.size shr 8) and 0xFF).toByte(), (vorbisBytes.size and 0xFF).toByte()))
            write(vorbisBytes)
        }.toByteArray()
    }
}
