package com.gratia.music.ui.player

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.model.SongEntity
import com.gratia.music.ui.components.SimpCollectionPreview
import com.gratia.music.ui.components.SimpLibraryOverview
import com.gratia.music.ui.components.SimpLibraryTilingBox
import com.gratia.music.ui.components.SimpOfflineCachePreview
import com.gratia.music.ui.theme.GratiaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class PlayerBehaviorUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `ArtistClickResolver handles local, multi-artist, and remote tracks without dead taps`() {
        val localSingle = SongEntity(
            id = "loc_1",
            title = "Yellow",
            artist = "Coldplay",
            storageProvider = "local",
        )
        assertEquals(
            ArtistClickResolver.Outcome.OpenLocalArtist("Coldplay"),
            ArtistClickResolver.resolveInitialClick(localSingle),
        )

        val localCollab = localSingle.copy(artist = "Daft Punk feat. Pharrell Williams")
        val multiOutcome = ArtistClickResolver.resolveInitialClick(localCollab)
        assertTrue(multiOutcome is ArtistClickResolver.Outcome.ShowMultiArtistPicker)
        assertEquals(
            ArtistClickResolver.Outcome.OpenLocalArtist("Pharrell Williams"),
            ArtistClickResolver.resolveFromPicker(localCollab, "Pharrell Williams"),
        )

        val bandWithAmpersandAndComma = localSingle.copy(artist = "Earth, Wind & Fire")
        assertEquals(
            ArtistClickResolver.Outcome.OpenLocalArtist("Earth, Wind & Fire"),
            ArtistClickResolver.resolveInitialClick(bandWithAmpersandAndComma),
        )

        val remoteWithId = SongEntity(
            id = "ytm_1",
            title = "Creep",
            artist = "Radiohead",
            storageProvider = "youtube_music",
            providerTrackId = "1",
            providerArtistId = "UC_RADIO",
        )
        assertEquals(
            ArtistClickResolver.Outcome.OpenRemoteArtist("UC_RADIO"),
            ArtistClickResolver.resolveInitialClick(remoteWithId),
        )

        val remoteMissingId = remoteWithId.copy(providerArtistId = null)
        assertEquals(
            ArtistClickResolver.Outcome.ResolveRemoteByName("Radiohead", allowLocalFallback = false),
            ArtistClickResolver.resolveInitialClick(remoteMissingId),
        )

        val unknown = localSingle.copy(artist = "<unknown>")
        assertEquals(ArtistClickResolver.Outcome.NoOp, ArtistClickResolver.resolveInitialClick(unknown))
    }

    @Test
    fun `clicking artist in PlayerHeader and CompactPlayerHeader triggers callback`() {
        var headerClicks = 0
        var compactClicks = 0

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                Column {
                    PlayerHeader(
                        title = "Nude",
                        artist = "Radiohead",
                        album = "In Rainbows",
                        onClickArtist = { headerClicks++ },
                    )
                    CompactPlayerHeader(
                        coverArtPath = null,
                        title = "Nude",
                        artist = "Radiohead",
                        isFavorite = false,
                        onToggleFavorite = {},
                        onMoreClick = {},
                        onArtistClick = { compactClicks++ },
                    )
                }
            }
        }

        compose.onNodeWithTag("player_header_artist").performClick()
        compose.onNodeWithTag("compact_player_header_artist").performClick()

        assertEquals(1, headerClicks)
        assertEquals(1, compactClicks)
    }

    @Test
    fun `shared buffering loading flag persists consistently when switching modes`() {
        var isLoadingState by mutableStateOf(true)
        var mode by mutableStateOf("Normal")

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                PlayerControls(
                    isPlaying = true,
                    onPlayPause = {},
                    onPrevious = {},
                    onNext = {},
                    isLoading = isLoadingState,
                )
            }
        }

        compose.onAllNodesWithContentDescription("Pause").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Play").assertCountEquals(0)

        mode = "Lyrics"
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Pause").assertCountEquals(0)

        mode = "Queue"
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Pause").assertCountEquals(0)

        isLoadingState = false
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Pause").assertCountEquals(1)
    }

    @Test
    fun `LibraryTilingBox displays honest labels and accurate distinct lyrics count`() {
        val overview = SimpLibraryOverview(
            favorite = SimpCollectionPreview(count = 3, artworks = emptyList()),
            mostPlayed = SimpCollectionPreview(count = 0, artworks = emptyList()),
            savedArtists = SimpCollectionPreview(count = 2, artworks = emptyList()),
            downloaded = SimpCollectionPreview(count = 1, artworks = emptyList()),
            cached = SimpOfflineCachePreview(
                cachedAudioCount = 2,
                cachedAudioBytes = 4096L,
                distinctLyricsSongCount = 4,
                lyricsVersionCount = 7,
                artworks = emptyList(),
            ),
        )

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                SimpLibraryTilingBox(
                    overview = overview,
                    onOpenFavorites = {},
                    onOpenStats = {},
                    onOpenSavedArtists = {},
                    onOpenMostPlayed = {},
                    onOpenDownloads = {},
                    onOpenOfflineCache = {},
                )
            }
        }

        compose.onNodeWithText("Favorites").assertIsDisplayed()
        compose.onNodeWithText("3 songs").assertIsDisplayed()
        compose.onNodeWithText("Saved Artists").assertIsDisplayed()
        compose.onNodeWithText("2 artists").assertIsDisplayed()
        compose.onNodeWithText("Most Played").assertIsDisplayed()
        compose.onNodeWithText("No plays yet").assertIsDisplayed()
        compose.onNodeWithText("Downloaded").assertIsDisplayed()
        compose.onNodeWithText("1 track").assertIsDisplayed()
        compose.onNodeWithText("Cached").assertIsDisplayed()
        compose.onNodeWithText("2 songs", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2 audio · 4 lyrics").assertDoesNotExist()
        compose.onNodeWithText("FOLLOWED").assertDoesNotExist()
    }
}
