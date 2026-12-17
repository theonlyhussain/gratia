package com.gratia.music.overhaul

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.MusicSource
import com.gratia.music.data.model.SongEntity
import com.gratia.music.lyrics.LyricLine
import com.gratia.music.lyrics.LyricWord
import com.gratia.music.player.AudioHardwareDescriptor
import com.gratia.music.player.AudioRoute
import com.gratia.music.player.MediaOutputManager
import com.gratia.music.provider.MusicProviderType
import com.gratia.music.provider.RemoteAlbumRef
import com.gratia.music.provider.RemoteArtistRef
import com.gratia.music.provider.RemoteTrack
import com.gratia.music.provider.RemoteTrackMapper
import com.gratia.music.provider.ytmusic.innertube.InnertubeParser
import com.gratia.music.provider.ytmusic.model.SearchResult
import com.gratia.music.ui.components.PlaylistEditorSheet
import com.gratia.music.ui.components.SongInfoDialog
import com.gratia.music.ui.lyrics.LyricFocusSide
import com.gratia.music.ui.lyrics.LyricsLine
import com.gratia.music.ui.onboarding.PermissionManager
import com.gratia.music.ui.onboarding.WelcomeScreen
import com.gratia.music.ui.player.PlayerDock
import com.gratia.music.ui.player.extractVectorSubpaths
import com.gratia.music.ui.player.morphContours
import com.gratia.music.ui.player.playerSkipPose
import com.gratia.music.ui.player.playerSkipTarget
import com.gratia.music.ui.screens.YouScreen
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.updater.UpdateManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class GratiaOverhaulVerificationTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // ── P2: PlayerDock Geometry & Open Fraction Interpolation ────────────────

    @Test
    fun `PlayerDock computeOpenFraction and artwork rect interpolation map collapsed to expanded smoothly`() {
        assertEquals(0f, PlayerDock.computeOpenFraction(offsetPx = 1000f, travelPx = 1000f), 0.001f)
        assertEquals(1f, PlayerDock.computeOpenFraction(offsetPx = 0f, travelPx = 1000f), 0.001f)
        assertEquals(0.5f, PlayerDock.computeOpenFraction(offsetPx = 500f, travelPx = 1000f), 0.001f)
        assertEquals(0f, PlayerDock.computeOpenFraction(offsetPx = Float.NaN, travelPx = 1000f), 0.001f)
        assertEquals(1f, PlayerDock.computeOpenFraction(offsetPx = -20f, travelPx = 1000f), 0.001f)

        val miniRect = Rect(16f, 800f, 64f, 848f)
        val openRect = Rect(40f, 120f, 360f, 440f)

        val midRect = PlayerDock.interpolateArtworkRect(miniRect, openRect, openFraction = 0.5f)
        assertEquals(28f, midRect.left, 0.01f)
        assertEquals(460f, midRect.top, 0.01f)
        assertEquals(212f, midRect.right, 0.01f)
        assertEquals(644f, midRect.bottom, 0.01f)

        assertEquals(openRect, PlayerDock.interpolateArtworkRect(null, openRect, openFraction = 0.25f))
        assertEquals(10.dp, PlayerDock.interpolateCorner(8.dp, 12.dp, openFraction = 0.5f))
    }

    // ── P3: Transport Play-Pause Morph & Skip Motion Physics ─────────────────

    @Test
    fun `PlayPause morph contours and Skip conveyor subpaths resolve on Material Rounded icons`() {
        val morph = morphContours(Icons.Rounded.PlayArrow, Icons.Rounded.Pause)
        assertEquals("Play -> Pause morph should pair two bar/half contours", 2, morph.size)
        assertTrue(morph.all { (a, b) -> a.isNotEmpty() && a.size == b.size })

        val ffSubpaths = extractVectorSubpaths(Icons.Rounded.FastForward)
        val rwSubpaths = extractVectorSubpaths(Icons.Rounded.FastRewind)
        assertEquals(2, ffSubpaths.size)
        assertEquals(2, rwSubpaths.size)

        assertEquals(2f, playerSkipTarget(cycles = 0.25f, target = 1f), 0.001f)
        assertEquals(2f, playerSkipTarget(cycles = 1.0f, target = 1.0f), 0.001f)

        val startPose = playerSkipPose(0f)
        assertEquals(1f, startPose.frontAlpha, 0.001f)
        assertEquals(0f, startPose.newAlpha, 0.001f)

        val endPose = playerSkipPose(1f)
        assertEquals(0f, endPose.frontAlpha, 0.001f)
        assertEquals(1f, endPose.survivorTravel, 0.001f)
        assertEquals(1f, endPose.newAlpha, 0.001f)
    }

    // ── P4: MediaOutputManager Classification, BT Dedup & Fallback ──────────

    @Test
    fun `MediaOutputManager deduplicates phone outputs and Bluetooth profiles while handling permission degradation`() {
        val raw = listOf(
            AudioHardwareDescriptor(deviceId = 1, name = "Pixel", deviceType = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE),
            AudioHardwareDescriptor(deviceId = 2, name = "Pixel", deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            AudioHardwareDescriptor(
                deviceId = 10,
                name = "Sony WH-1000XM5",
                deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                address = "AA:BB:CC:DD:EE:FF",
            ),
            AudioHardwareDescriptor(
                deviceId = 11,
                name = "Sony WH-1000XM5",
                deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                address = "AA:BB:CC:DD:EE:FF",
            ),
            AudioHardwareDescriptor(
                deviceId = 12,
                name = "Sony WH-1000XM5",
                deviceType = AudioDeviceInfo.TYPE_BLE_HEADSET,
                address = "AA:BB:CC:DD:EE:FF",
            ),
        )

        val result = MediaOutputManager.classifyHardwareRoutes(
            descriptors = raw,
            preferredDeviceId = 12,
            activeCastRouteId = null,
            bluetoothNamesAllowed = true,
        )

        assertEquals(2, result.routes.size)
        val speaker = result.routes.first { it.id == "phone_speaker" }
        val bt = result.routes.first { it.id.startsWith("bt_") }
        assertEquals("This phone", speaker.name)
        assertEquals(AudioRoute.RouteType.BLUETOOTH, bt.type)
        assertEquals("Sony WH-1000XM5", bt.name)
        // BLE Audio outranks A2DP and SCO for the same headset
        assertEquals(12, bt.deviceId)
        assertTrue(bt.isSelected)
        assertEquals(bt.id, result.activeRouteId)

        // When user explicitly selects Phone Speaker while BT stays connected, Phone Speaker remains active
        val speakerPinned = MediaOutputManager.classifyHardwareRoutes(
            descriptors = raw,
            preferredDeviceId = 2,
            activeCastRouteId = null,
            bluetoothNamesAllowed = true,
        )
        assertEquals("phone_speaker", speakerPinned.activeRouteId)

        // When preferred BT disconnects, selection falls back cleanly without ghost active routes
        val afterDisconnect = MediaOutputManager.classifyHardwareRoutes(
            descriptors = raw.filterNot { it.deviceType != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER },
            preferredDeviceId = 12,
            activeCastRouteId = null,
            bluetoothNamesAllowed = true,
        )
        assertEquals(1, afterDisconnect.routes.size)
        assertEquals("phone_speaker", afterDisconnect.activeRouteId)

        // When BLUETOOTH_CONNECT is missing on API 31+, route label stays clean and non-blank
        val maskedBt = MediaOutputManager.classifyHardwareRoutes(
            descriptors = listOf(
                AudioHardwareDescriptor(deviceId = 20, name = "", deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
            bluetoothNamesAllowed = false,
        )
        assertEquals(
            "Bluetooth Audio",
            maskedBt.routes.first { it.type == AudioRoute.RouteType.BLUETOOTH }.name,
        )
    }

    // ── P5 & P6: Typed Search History, Album Preservation & SongInfoDialog ───

    @Test
    fun `SettingsDataStore search history stores deduplicated songs albums artists and queries`() = runBlocking {
        val store = SettingsDataStore(context)
        store.clearSearchHistory()

        val albumSong = SongEntity(
            id = "ytm_deckdark",
            title = "Decks Dark",
            artist = "Radiohead",
            album = "A Moon Shaped Pool",
            storageProvider = MusicProviderType.YOUTUBE_MUSIC.id,
            providerTrackId = "deckdark",
        )
        store.addSearchHistoryEntry(
            SettingsDataStore.SearchHistoryEntry(
                kind = SettingsDataStore.SearchHistoryKind.SONG,
                key = "song:ytm_deckdark",
                title = albumSong.title,
                subtitle = albumSong.artist,
                song = albumSong,
            ),
        )
        store.addSearchHistoryEntry(
            SettingsDataStore.SearchHistoryEntry(
                kind = SettingsDataStore.SearchHistoryKind.ALBUM,
                key = "album:MPREb_moon",
                title = "A Moon Shaped Pool",
                subtitle = "Radiohead",
                browseId = "MPREb_moon",
            ),
        )
        // Re-adding song promotes it to top without creating duplicate entry
        store.addSearchHistoryEntry(
            SettingsDataStore.SearchHistoryEntry(
                kind = SettingsDataStore.SearchHistoryKind.SONG,
                key = "song:ytm_deckdark",
                title = albumSong.title,
                subtitle = albumSong.artist,
                song = albumSong,
            ),
        )

        val entries = store.searchHistoryEntriesFlow.first()
        assertEquals(2, entries.size)
        assertEquals("song:ytm_deckdark", entries.first().key)
        assertEquals(albumSong.album, entries.first().song?.album)

        store.removeSearchHistoryEntry("album:MPREb_moon")
        assertEquals(1, store.searchHistoryEntriesFlow.first().size)

        store.clearSearchHistory()
        assertTrue(store.searchHistoryEntriesFlow.first().isEmpty())
    }

    @Test
    fun `InnertubeParser and RemoteTrackMapper preserve album name even when menu browse endpoint or null id`() {
        val searchJson = Json.parseToJsonElement(
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "vid_daydream" },
                                  "flexColumns": [
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": {
                                          "runs": [{
                                            "text": "Daydreaming",
                                            "navigationEndpoint": {
                                              "watchEndpoint": { "videoId": "vid_daydream" }
                                            }
                                          }]
                                        }
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": {
                                          "runs": [
                                            { "text": "Radiohead" },
                                            { "text": " • " },
                                            { "text": "A Moon Shaped Pool" },
                                            { "text": " • " },
                                            { "text": "6:24" }
                                          ]
                                        }
                                      }
                                    }
                                  ],
                                  "menu": {
                                    "menuRenderer": {
                                      "items": [{
                                        "menuNavigationItemRenderer": {
                                          "text": { "runs": [{ "text": "Go to album" }] },
                                          "navigationEndpoint": {
                                            "browseEndpoint": {
                                              "browseId": "MPREb_pool",
                                              "browseEndpointContextSupportedConfigs": {
                                                "browseEndpointContextMusicConfig": {
                                                  "pageType": "MUSIC_PAGE_TYPE_ALBUM"
                                                }
                                              }
                                            }
                                          }
                                        }
                                      }]
                                    }
                                  }
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnertubeParser.parseSearch(searchJson)
        val songItem = parsed.filterIsInstance<SearchResult.Track>().firstOrNull()
        assertNotNull(songItem)
        assertEquals("A Moon Shaped Pool", songItem?.song?.albumName)
        assertEquals("MPREb_pool", songItem?.song?.albumId)

        val unlinkedTrack = RemoteTrack(
            id = "track_no_album_id",
            videoId = "track_no_album_id",
            title = "Ful Stop",
            artists = listOf(RemoteArtistRef(id = null, name = "Radiohead")),
            album = RemoteAlbumRef(id = null, name = "A Moon Shaped Pool"),
        )
        val entity = RemoteTrackMapper.toSongEntity(unlinkedTrack)
        assertEquals("A Moon Shaped Pool", entity.album)
    }

    @Test
    fun `SongInfoDialog omits Date Added and Play Count while retaining track metadata`() {
        val song = SongEntity(
            id = "ytm_info_1",
            title = "Everything In Its Right Place",
            artist = "Radiohead",
            album = "Kid A",
            durationMs = 251_000L,
            storageProvider = MusicProviderType.YOUTUBE_MUSIC.id,
            providerTrackId = "info_1",
            playCount = 42,
        )

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                SongInfoDialog(song = song, onDismiss = {})
            }
        }

        compose.onNodeWithText("Everything In Its Right Place").assertIsDisplayed()
        compose.onNodeWithText("Kid A").assertIsDisplayed()
        compose.onNodeWithText("Date Added").assertDoesNotExist()
        compose.onNodeWithText("Play Count").assertDoesNotExist()
        compose.onNodeWithText("42").assertDoesNotExist()
    }

    // ── P7: Background / Bracketed Vocals Inside LyricsLine Focus Column ─────

    @Test
    fun `LyricsLine renders background vocal inside active window and hides outside window`() {
        val line = LyricLine(
            startMs = 1_000L,
            text = "Lead vocal line",
            words = listOf(LyricWord(1_000L, 4_000L, "Lead vocal line")),
            endMs = 4_000L,
            background = LyricLine(
                startMs = 1_500L,
                text = "(oh yeah)",
                words = listOf(LyricWord(1_500L, 2_500L, "(oh yeah)")),
                endMs = 2_500L,
            ),
        )
        val clock = mutableLongStateOf(2_000L)

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                LyricsLine(
                    line = line,
                    isActiveLine = true,
                    nextLineStartMs = 4_500L,
                    clock = clock,
                    focusDistance = 0,
                    focusSide = LyricFocusSide.Active,
                    reduceAnimation = true,
                )
            }
        }

        compose.onNodeWithText("Lead vocal line").assertIsDisplayed()
        compose.onAllNodesWithText("(oh yeah)").let { nodes ->
            assertTrue("Expected background vocal inside active window", nodes.fetchSemanticsNodes().isNotEmpty())
        }

        clock.longValue = 3_900L
        compose.waitForIdle()
        assertTrue(
            "Expected background vocal to disappear once its endMs has elapsed",
            compose.onAllNodesWithText("(oh yeah)").fetchSemanticsNodes().isEmpty(),
        )
    }

    // ── P8: PlaylistEditorSheet Blank Validation & Double-Submit Guard ───────

    @Test
    fun `PlaylistEditorSheet validates blank name and trims submitted name with double-tap protection`() {
        var saveCount = 0
        var savedName: String? = null
        var addMusicCount = 0

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                PlaylistEditorSheet(
                    onDismiss = {},
                    onSave = { name, _, _ ->
                        saveCount++
                        savedName = name
                    },
                    onAddMusic = { _, _, _ -> addMusicCount++ },
                )
            }
        }

        // Blank name blocks Save and shows validation error
        compose.onNodeWithText("Done").performClick()
        assertEquals(0, saveCount)
        compose.onNodeWithText("Please enter a playlist name").performScrollTo().assertIsDisplayed()

        // Blank name also blocks Add Music
        compose.onNodeWithText("Add Music").performScrollTo().performClick()
        assertEquals(0, addMusicCount)

        // Valid name submits once cleanly trimmed
        compose.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextInput("  Late Night Drive  ")
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Done").performClick()

        assertEquals(1, saveCount)
        assertEquals("Late Night Drive", savedName)
    }

    // ── P9 & P10: Settings Online Data Removal & Zero-Permission Welcome ───

    @Test
    fun `PermissionManager requests no startup permissions and WelcomeScreen completes onboarding cleanly`() {
        assertTrue(PermissionManager.getRequiredPermissions().isEmpty())

        var continued = false
        val store = SettingsDataStore(context)
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                WelcomeScreen(
                    selectedTheme = ThemeOption.DARK,
                    settingsDataStore = store,
                    onContinue = { continued = true },
                )
            }
        }

        compose.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                compose.onNodeWithText("Welcome to Gratia").assertIsDisplayed()
                compose.onNodeWithText("Get Started").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText("Get Started").performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { continued }
        assertTrue("Expected WelcomeScreen Get Started to finish onboarding directly", continued)
    }

    @Test
    fun `YouScreen omits Online Data toggle while retaining Playback and Library sections`() {
        val db = Room.inMemoryDatabaseBuilder(context, GratiaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            compose.setContent {
                GratiaTheme(themeOption = ThemeOption.DARK) {
                    YouScreen(
                        onNavigateBack = {},
                        onNavigateToStorage = {},
                        onNavigateToListeningHistory = {},
                        onNavigateToAppearance = {},
                        onNavigateToEqualizer = {},
                        onNavigateToUpdate = {},
                        onNavigateToLibrarySettings = {},
                        onNavigateToAbout = {},
                        onNavigateToPlayback = {},
                        onNavigateToLyrics = {},
                        onNavigateToDownloads = {},
                        profileDaoProvider = { db.userProfileDao() },
                        updateManagerProvider = { UpdateManager(context) },
                    )
                }
            }

            compose.waitForIdle()
            compose.onNodeWithText("Online Data").assertDoesNotExist()
            compose.onNodeWithText("Playback & Streaming Quality").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Storage & Cache").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("About Gratia").performScrollTo().assertIsDisplayed()
        } finally {
            db.close()
        }
    }
}
