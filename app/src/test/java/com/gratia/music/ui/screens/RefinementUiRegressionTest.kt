package com.gratia.music.ui.screens

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.model.SongEntity
import com.gratia.music.provider.RemoteArtistRef
import com.gratia.music.provider.RemoteTrack
import com.gratia.music.ui.components.PlaybackIndicatorState
import com.gratia.music.ui.components.SongTrackIndexOrIndicator
import com.gratia.music.ui.lyrics.LyricsDebugPolicy
import com.gratia.music.ui.lyrics.lyricBlurRadiusForRow
import com.gratia.music.ui.theme.ArtworkPalette
import com.gratia.music.ui.theme.GratiaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class RefinementUiRegressionTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `offline playback indicator marks only the active song and becomes static when paused`() {
        val currentId = "ytm_ling1"
        val songs = listOf(
            SongEntity(
                id = "ytm_zomb1",
                title = "Zombie",
                artist = "The Cranberries",
                isDownloaded = true,
                downloadPath = "/data/user/0/app/zombie.m4a",
            ),
            SongEntity(
                id = currentId,
                title = "Linger",
                artist = "The Cranberries",
                isDownloaded = true,
                downloadPath = "/data/user/0/app/linger.m4a",
            ),
            SongEntity(
                id = "ytm_drea1",
                title = "Dreams",
                artist = "The Cranberries",
                isDownloaded = true,
                downloadPath = "/data/user/0/app/dreams.m4a",
            ),
        )

        // Pure identity truth
        assertFalse(PlaybackIndicatorState.isActivelyPlaying(songs[0].id, currentId, true))
        assertTrue(PlaybackIndicatorState.isActivelyPlaying(songs[1].id, currentId, true))
        assertFalse(PlaybackIndicatorState.isActivelyPlaying(songs[1].id, currentId, false))

        // Active song paused -> static indicator on active song only ("Paused"), zero "Playing" nodes.
        // Also passes isPlaying = true on inactive downloaded rows to prove the component itself ignores it when isActive = false.
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                Column {
                    songs.forEachIndexed { idx, s ->
                        val active = PlaybackIndicatorState.isCurrentTrack(s.id, currentId)
                        SongTrackIndexOrIndicator(
                            index = idx,
                            isActive = active,
                            isPlaying = if (active) false else true,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Playing").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Paused").assertCountEquals(1)
        compose.onNodeWithText("1").assertIsDisplayed()
        compose.onNodeWithText("3").assertIsDisplayed()
    }

    @Test
    fun `lyrics settings hides developer scroll debug UI and blur policy keeps inactive lines blurred`() {
        assertFalse(
            LyricsDebugPolicy.shouldRenderScrollDebug(
                isDebugBuild = false,
                isDeveloperMode = true,
                scrollDebugEnabled = true,
            ),
        )
        assertFalse(
            LyricsDebugPolicy.shouldRenderScrollDebug(
                isDebugBuild = true,
                isDeveloperMode = false,
                scrollDebugEnabled = true,
            ),
        )
        assertTrue(
            LyricsDebugPolicy.shouldRenderScrollDebug(
                isDebugBuild = true,
                isDeveloperMode = true,
                scrollDebugEnabled = true,
            ),
        )

        assertEquals(
            0.dp,
            lyricBlurRadiusForRow(
                isActiveLine = true,
                focusDistance = 0,
                isBrowsing = false,
                reduceAnimation = false,
                blurUnfocused = true,
                canBlur = true,
            ),
        )
        assertTrue(
            lyricBlurRadiusForRow(
                isActiveLine = false,
                focusDistance = 1,
                isBrowsing = false,
                reduceAnimation = false,
                blurUnfocused = true,
                canBlur = true,
            ) >= 3.dp,
        )
        assertTrue(
            lyricBlurRadiusForRow(
                isActiveLine = false,
                focusDistance = 4,
                isBrowsing = false,
                reduceAnimation = false,
                blurUnfocused = true,
                canBlur = true,
            ) >= 5.dp,
        )

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                SettingsLyricsScreen(onNavigateBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Lyrics").assertIsDisplayed()
        compose.onNodeWithText("DEVELOPER").assertDoesNotExist()
        compose.onNodeWithText("Lyrics scroll debug").assertDoesNotExist()
    }

    @Test
    fun `about screen removes Instagram Special Thanks and Privacy Policy while preserving repository and licenses`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                AboutScreenContent(
                    onNavigateBack = {},
                    onNavigateToLicenses = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("About Gratia").assertIsDisplayed()
        compose.onNodeWithText("GitHub Repository").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open-Source Licenses").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Instagram").assertDoesNotExist()
        compose.onNodeWithText("Special Thanks").assertDoesNotExist()
        compose.onNodeWithText("Privacy Policy").assertDoesNotExist()
    }

    @Test
    fun `artist top songs carousel allocates spacious width, renders per-song artwork, and plays clicked track`() {
        assertTrue("Expected >= 280.dp on 360dp phone, got ${topSongsColumnWidth(360.dp)}", topSongsColumnWidth(360.dp) >= 280.dp)
        assertTrue("Expected >= 310.dp on 400dp phone, got ${topSongsColumnWidth(400.dp)}", topSongsColumnWidth(400.dp) >= 310.dp)

        val localCoverFile = tempFolder.newFile("track_cover.png")
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).let { bmp ->
            FileOutputStream(localCoverFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }

        val tracks = listOf(
            "Zombie",
            "Linger",
            "Dreams",
            "Ode To My Family",
            "Animal Instinct",
            "Salvation",
        ).mapIndexed { index, title ->
            RemoteTrack(
                id = "ytm_$index",
                title = title,
                artists = listOf(RemoteArtistRef(id = "art1", name = "The Cranberries")),
                artworkUrl = localCoverFile.absolutePath,
                videoId = "vid_$index",
            )
        }
        val activeSong = SongEntity(
            id = "ytm_vid_0",
            title = "Zombie",
            artist = "The Cranberries",
            providerTrackId = "vid_0",
        )
        var clickedIndex = -1

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                ArtistTopSongsCarousel(
                    tracks = tracks,
                    palette = ArtworkPalette.fallback(dark = true),
                    currentSong = activeSong,
                    isPlaying = true,
                    onSongClick = { _, index -> clickedIndex = index },
                    onSongLongPress = {},
                )
            }
        }
        compose.waitForIdle()

        // First stacked column shows tracks 1..4 with square artwork descriptions
        listOf("Zombie", "Linger", "Dreams", "Ode To My Family").forEach { title ->
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithContentDescription("$title cover art").assertIsDisplayed()
        }
        compose.onAllNodesWithContentDescription("Playing").assertCountEquals(1)

        compose.onNodeWithText("Linger").performClick()
        assertEquals(1, clickedIndex)
    }

    @Test
    fun `licenses screen displays Gratia GPL-3_0 license, resolved third-party libraries, filtering, and notice dialog`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                LicensesScreen(onNavigateBack = {})
            }
        }
        compose.onNodeWithText(OpenSourceLicensesCatalog.GRATIA_LICENSE_NAME).assertIsDisplayed()
        compose.onNodeWithText("Search library, package or license").performScrollTo().performTextInput("jsoup")
        compose.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                compose.onNodeWithText("jsoup Java HTML Parser").assertExists()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText("jsoup Java HTML Parser").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("jsoup Java HTML Parser").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Close").assertIsDisplayed()
    }
}
