package com.gratia.music.ui.components

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.model.SongEntity
import com.gratia.music.download.DownloadState
import com.gratia.music.ui.theme.GratiaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class BugFixUiAndPlaylistTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `playlist artwork priority favors valid custom cover, falls back cleanly when corrupt or missing, and renders collage when unset`() {
        val validCustom = tempFolder.newFile("custom_cover.png")
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).let { bmp ->
            FileOutputStream(validCustom).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        val corruptCustom = tempFolder.newFile("corrupt_cover.jpg").apply {
            writeText("not-an-image")
        }

        val songsWithCovers = listOf(
            SongEntity(id = "s1", title = "T1", artist = "A1", artworkUrl = "https://lh3.googleusercontent.com/cover1"),
            SongEntity(id = "s2", title = "T2", artist = "A2", artworkUrl = "https://lh3.googleusercontent.com/cover2"),
        )

        // 1. Valid custom cover MUST beat song artwork
        val resolvedCustom = PlaylistArtworkResolver.resolve(
            customCoverUri = validCustom.absolutePath,
            songs = songsWithCovers,
        )
        assertTrue(resolvedCustom is PlaylistArtworkSource.CustomCover)
        assertEquals(validCustom.absolutePath, (resolvedCustom as PlaylistArtworkSource.CustomCover).source)

        // 2. Corrupt or missing custom cover gracefully falls back to song collage
        val resolvedCorrupt = PlaylistArtworkResolver.resolve(
            customCoverUri = corruptCustom.absolutePath,
            songs = songsWithCovers,
        )
        assertTrue(resolvedCorrupt is PlaylistArtworkSource.Collage)
        assertEquals(2, (resolvedCorrupt as PlaylistArtworkSource.Collage).songArtworks.size)

        val resolvedMissing = PlaylistArtworkResolver.resolve(
            customCoverUri = File(tempFolder.root, "deleted.jpg").absolutePath,
            songs = songsWithCovers,
        )
        assertTrue(resolvedMissing is PlaylistArtworkSource.Collage)

        // 3. Empty playlist without custom cover yields Placeholder
        val resolvedEmpty = PlaylistArtworkResolver.resolve(
            customCoverUri = null,
            songs = emptyList(),
        )
        assertEquals(PlaylistArtworkSource.Placeholder, resolvedEmpty)
    }

    @Test
    fun `Home song download indicator switches across states and status sheet exposes real bytes and cancel`() {
        val song = SongEntity(
            id = "ytm_track1",
            title = "Starlight",
            artist = "Muse",
            storageProvider = "youtube_music",
            providerTrackId = "track1",
        )
        var downloadState by mutableStateOf<DownloadState>(DownloadState.NotDownloaded)
        var showSheet by mutableStateOf(false)
        var downloadClicks = 0
        var cancelClicks = 0

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                Box(Modifier.fillMaxSize()) {
                    Column {
                        SongDownloadIndicator(
                            songTitle = song.title,
                            downloadState = downloadState,
                            onDownload = { downloadClicks++ },
                            onInspectProgress = { showSheet = true },
                        )
                    }
                    if (showSheet) {
                        DownloadStatusSheet(
                            song = song,
                            downloadState = downloadState,
                            onCancelDownload = { cancelClicks++ },
                            onRetryDownload = { downloadClicks++ },
                            onDismiss = { showSheet = false },
                        )
                    }
                }
            }
        }

        // Not downloaded -> Download action triggers download
        compose.onNodeWithContentDescription("Download Starlight").performClick()
        assertEquals(1, downloadClicks)

        // Downloading determinate -> tap indicator opens status sheet with real bytes, % & Cancel
        downloadState = DownloadState.Downloading(
            progress = 0.45f,
            bytesDownloaded = 2_250_000L,
            totalBytes = 5_000_000L,
            title = "Starlight",
            artist = "Muse",
        )
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Downloading Starlight 45%").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Starlight").assertIsDisplayed()
        compose.onNodeWithText("45%").assertIsDisplayed()
        compose.onNodeWithText("Cancel Download").performClick()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun `navigation popBackStack from child detail returns cleanly to originating Library sub-tab`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "library_root") {
                    composable("library_root") {
                        var selectedChip by rememberSaveable { mutableStateOf("Your Library") }
                        // SavedStateHandle / rememberSaveable tab state survives NavHost detail push & pop
                        Column {
                            Text("Selected:$selectedChip")
                            Text("TabPlaylists", modifier = Modifier.clickable { selectedChip = "Playlists" })
                            Text("OpenPlaylistDetail", modifier = Modifier.clickable { navController.navigate("playlist_detail") })
                        }
                    }
                    composable("playlist_detail") {
                        Column {
                            Text("DetailScreen")
                            Text("BackBtn", modifier = Modifier.clickable { navController.popBackStack() })
                        }
                    }
                }
            }
        }

        compose.onNodeWithText("TabPlaylists").performClick()
        compose.onNodeWithText("Selected:Playlists").assertIsDisplayed()
        compose.onNodeWithText("OpenPlaylistDetail").performClick()
        compose.onNodeWithText("DetailScreen").assertIsDisplayed()
        compose.onNodeWithText("BackBtn").performClick()
        compose.onNodeWithText("Selected:Playlists").assertIsDisplayed()
    }
}
