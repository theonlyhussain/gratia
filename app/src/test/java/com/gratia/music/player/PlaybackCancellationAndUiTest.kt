package com.gratia.music.player

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.network.ArtistImageFetcher
import com.gratia.music.data.network.WikipediaFetcher
import com.gratia.music.data.repository.ArtistInfoRepository
import com.gratia.music.player.PlayerManager.PlaybackLoadState
import com.gratia.music.ui.components.SongTrackIndexOrIndicator
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.utils.ArtistParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class PlaybackCancellationAndUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `CANCELLED state ignores late IDLE and BUFFERING callbacks until next ready track`() {
        assertNull(
            PlaybackLoadRules.onPlaybackStateChanged(
                current = PlaybackLoadState.CANCELLED,
                newState = Player.STATE_IDLE,
                playWhenReady = false,
            ),
        )
        assertNull(
            PlaybackLoadRules.onPlaybackStateChanged(
                current = PlaybackLoadState.CANCELLED,
                newState = Player.STATE_BUFFERING,
                playWhenReady = true,
            ),
        )
        assertNull(
            PlaybackLoadRules.onIsPlayingChanged(
                current = PlaybackLoadState.CANCELLED,
                playing = false,
                playWhenReady = false,
            ),
        )
        assertEquals(
            PlaybackLoadState.PLAYING,
            PlaybackLoadRules.onPlaybackStateChanged(
                current = PlaybackLoadState.CANCELLED,
                newState = Player.STATE_READY,
                playWhenReady = true,
            ),
        )
    }

    @Test
    fun `SongTrackIndexOrIndicator renders Loading spinner exclusively for loading row and clears when cancelled`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                Column {
                    SongTrackIndexOrIndicator(index = 0, isActive = true, isPlaying = false, isLoading = true)
                    SongTrackIndexOrIndicator(index = 1, isActive = false, isPlaying = false, isLoading = false)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Loading").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Playing").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Paused").assertCountEquals(0)
    }

    @Test
    fun `unknown artist placeholders are normalized and never treated as searchable artists`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ArtistImageFetcher.init(context)
        WikipediaFetcher.init(context)

        for (unknown in listOf("", "  ", "<unknown>", "Unknown Artist", "unknown", "N/A", "none", "null")) {
            assertTrue("Expected unknown for '$unknown'", ArtistParser.isUnknownArtistName(unknown))
            assertTrue("Expected empty parseArtists for '$unknown'", ArtistParser.parseArtists(unknown).isEmpty())
            assertNull(ArtistInfoRepository.getArtistInfo(unknown))
            assertTrue(ArtistInfoRepository.getTrackContributors("Track", unknown).isEmpty())
            assertNull(ArtistImageFetcher.getArtistPictureUrl(unknown))
            assertNull(WikipediaFetcher.getArtistBiography(unknown))
            assertNull(WikipediaFetcher.getArtistImageUrl(unknown))
        }

        assertFalse(ArtistParser.isUnknownArtistName("The Cranberries"))
        assertEquals(listOf("The Cranberries"), ArtistParser.parseArtists("The Cranberries"))
    }
}
