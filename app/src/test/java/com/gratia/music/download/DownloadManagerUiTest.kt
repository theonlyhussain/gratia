package com.gratia.music.download

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.ui.components.DownloadManagerSheet
import com.gratia.music.ui.components.TopBarDownloadButton
import com.gratia.music.ui.theme.GratiaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class DownloadManagerUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `batch summary aggregates byte progress hides after ack and preserves reconciled offline flags`() {
        val holder = DownloadStateHolder()

        // Pre-existing reconciled download from prior session does NOT pop up indicator on Home
        holder.recordMetadata(
            key = "old1",
            songId = "ytm_old1",
            title = "Earlier Song",
            artist = "Artist",
            acknowledged = true,
        )
        holder.setDownloaded("old1", markUnacknowledged = false)
        assertFalse(holder.batchSummary.value.shouldShowIndicator)
        assertEquals(DownloadState.Downloaded, holder.stateFor("old1"))

        // Enqueue 2 live downloads: 2MB/4MB and 1MB/6MB -> 3MB/10MB = 0.3f overall progress
        holder.setResolving("k1", title = "Numb", artist = "Linkin Park", songId = "ytm_k1")
        holder.setDownloading("k1", progress = 0.5f, bytesDownloaded = 2_000_000L, totalBytes = 4_000_000L)
        holder.setDownloading(
            "k2",
            progress = 1f / 6f,
            bytesDownloaded = 1_000_000L,
            totalBytes = 6_000_000L,
            title = "Faint",
            artist = "Linkin Park",
        )

        val activeSummary = holder.batchSummary.value
        assertTrue(activeSummary.shouldShowIndicator)
        assertTrue(activeSummary.hasActiveDownloads)
        assertEquals(2, activeSummary.activeCount)
        assertEquals(0.3f, activeSummary.overallProgress ?: -1f, 0.001f)

        // Finish k1, fail k2 -> still shows indicator as unacknowledged result
        holder.setDownloaded("k1")
        holder.setFailed("k2", "HTTP 503")
        val doneSummary = holder.batchSummary.value
        assertTrue(doneSummary.shouldShowIndicator)
        assertFalse(doneSummary.hasActiveDownloads)
        assertEquals(1, doneSummary.unacknowledgedCompletedCount)
        assertEquals(1, doneSummary.unacknowledgedFailedCount)

        // Acknowledge -> indicator hides, yet terminal Downloaded state on k1 stays intact
        holder.acknowledgeFinished()
        assertFalse(holder.batchSummary.value.shouldShowIndicator)
        assertEquals(DownloadState.Downloaded, holder.stateFor("k1"))
        assertTrue(holder.stateFor("k2") is DownloadState.Failed)

        // Clear finished -> removes failed error, retains Downloaded terminal state in state map
        holder.clearFinished()
        assertEquals(DownloadState.Downloaded, holder.stateFor("k1"))
        assertEquals(DownloadState.NotDownloaded, holder.stateFor("k2"))
    }

    @Test
    fun `TopBarDownloadButton shows only when active or unacknowledged and disappears after ack`() {
        val holder = DownloadStateHolder()
        var clicks = 0

        compose.setContent {
            val summary by holder.batchSummary.collectAsState()
            GratiaTheme(themeOption = ThemeOption.DARK) {
                TopBarDownloadButton(
                    summary = summary,
                    onClick = { clicks++ },
                )
            }
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().size)

        compose.runOnUiThread {
            holder.setDownloading("t1", progress = 0.45f, bytesDownloaded = 450L, totalBytes = 1000L, title = "Track 1", artist = "Muse")
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Downloads (1 active 45%)").assertIsDisplayed().performClick()
        assertEquals(1, clicks)

        compose.runOnUiThread {
            holder.setDownloaded("t1")
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Downloads (1 completed)").assertIsDisplayed()

        compose.runOnUiThread {
            holder.acknowledgeFinished()
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun `DownloadManagerSheet displays per-item actions and invokes cancel retry and clear callbacks`() {
        val holder = DownloadStateHolder()
        holder.setDownloading("active1", progress = 0.6f, bytesDownloaded = 3_000_000L, totalBytes = 5_000_000L, title = "Starlight", artist = "Muse")
        holder.setResolving("fail1", title = "Hysteria", artist = "Muse")
        holder.setFailed("fail1", "Connection lost")

        val cancelled = mutableListOf<String>()
        val retried = mutableListOf<String>()
        var cancelAllCount = 0
        var retryFailedCount = 0
        var ackCount = 0

        compose.setContent {
            val items by holder.managerItems.collectAsState()
            val summary by holder.batchSummary.collectAsState()
            GratiaTheme(themeOption = ThemeOption.DARK) {
                DownloadManagerSheet(
                    items = items,
                    summary = summary,
                    onCancelItem = { cancelled += it },
                    onRetryItem = { retried += it },
                    onCancelAll = { cancelAllCount++ },
                    onRetryAllFailed = { retryFailedCount++ },
                    onClearFinished = {},
                    onAcknowledge = { ackCount++ },
                    onDismiss = {},
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Starlight").assertIsDisplayed()
        compose.onNodeWithText("Hysteria").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel Starlight").performClick()
        compose.onNodeWithContentDescription("Retry Hysteria").performClick()
        compose.onNodeWithText("Cancel All").performClick()
        compose.onNodeWithText("Retry Failed").performClick()
        compose.waitForIdle()

        assertEquals(listOf("active1"), cancelled)
        assertEquals(listOf("fail1"), retried)
        assertEquals(1, cancelAllCount)
        assertEquals(1, retryFailedCount)
        assertTrue(ackCount >= 1)
    }
}
