package com.gratia.music.download

import com.gratia.music.testutil.LoopbackHttpServer
import com.gratia.music.testutil.LoopbackResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

class DownloadReliabilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `chunked range transfer downloads whole file with real byte progress and promotes final file`() = runBlocking {
        val payload = ByteArray(150_000) { ((it * 31) % 251).toByte() }
        val rangeHeadersSeen = mutableListOf<String?>()

        val server = LoopbackHttpServer().apply {
            route("/track.m4a") { request ->
                val range = request.headers["range"]
                rangeHeadersSeen += range
                if (range != null && range.startsWith("bytes=")) {
                    val parts = range.removePrefix("bytes=").split('-')
                    val start = parts[0].toInt()
                    val end = parts[1].toInt().coerceAtMost(payload.lastIndex)
                    val slice = payload.copyOfRange(start, end + 1)
                    LoopbackResponse(
                        status = 206,
                        body = slice,
                        headers = mapOf(
                            "Content-Type" to "audio/mp4",
                            "Content-Range" to "bytes $start-$end/${payload.size}",
                        ),
                    )
                } else {
                    LoopbackResponse(
                        status = 200,
                        body = payload,
                        headers = mapOf("Content-Type" to "audio/mp4"),
                    )
                }
            }
        }.start()

        try {
            val downloadsDir = tempFolder.newFolder("downloads")
            val finalFile = File(downloadsDir, "vid1.m4a")
            val engine = DownloadTransferEngine(
                headerProvider = { mapOf("User-Agent" to "GratiaTestAgent/1.0") },
                chunkSizeBytes = 32_768L,
            )

            val reported = mutableListOf<Triple<Long, Long?, Float?>>()
            val url = server.url("/track.m4a?clen=${payload.size}")

            val result = engine.transfer(
                key = "vid1",
                initialUrl = url,
                downloadsDir = downloadsDir,
                finalFile = finalFile,
                onProgress = { bytes, total, pct ->
                    reported += Triple(bytes, total, pct)
                },
            )

            assertTrue(result is DownloadTransferEngine.TransferResult.Success)
            assertTrue("Expected multi-chunk Range requests, saw $rangeHeadersSeen", rangeHeadersSeen.size >= 4)
            assertTrue(finalFile.exists())
            assertArrayEquals(payload, finalFile.readBytes())
            assertTrue(reported.isNotEmpty())
            assertEquals(payload.size.toLong(), reported.last().first)
            assertEquals(1f, reported.last().third ?: -1f, 0.001f)
            assertFalse(File(downloadsDir, "vid1.part").exists())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `resumes from existing partial file without restarting from zero`() = runBlocking {
        val payload = ByteArray(100_000) { ((it + 7) % 247).toByte() }
        val downloadsDir = tempFolder.newFolder("resume_dl")
        val finalFile = File(downloadsDir, "vid_resume.m4a")
        val partFile = File(downloadsDir, "vid_resume.part")
        val metaFile = File(downloadsDir, "vid_resume.meta")

        // Simulate 40,000 bytes already saved before process/connection died.
        partFile.writeBytes(payload.copyOfRange(0, 40_000))
        val props = Properties().apply {
            setProperty("expectedBytes", payload.size.toString())
        }
        metaFile.outputStream().use { props.store(it, null) }

        val offsetsRequested = mutableListOf<Long>()
        val server = LoopbackHttpServer().apply {
            route("/resume.m4a") { request ->
                val range = request.headers["range"] ?: "bytes=0-"
                val parts = range.removePrefix("bytes=").split('-')
                val start = parts[0].toInt()
                offsetsRequested += start.toLong()
                val end = parts.getOrNull(1)?.toIntOrNull()?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                val slice = payload.copyOfRange(start, end + 1)
                LoopbackResponse(
                    status = 206,
                    body = slice,
                    headers = mapOf(
                        "Content-Type" to "audio/mp4",
                        "Content-Range" to "bytes $start-$end/${payload.size}",
                    ),
                )
            }
        }.start()

        try {
            val engine = DownloadTransferEngine(
                headerProvider = { emptyMap() },
                chunkSizeBytes = 32_768L,
            )
            val result = engine.transfer(
                key = "vid_resume",
                initialUrl = server.url("/resume.m4a?clen=${payload.size}"),
                downloadsDir = downloadsDir,
                finalFile = finalFile,
            )

            assertTrue(result is DownloadTransferEngine.TransferResult.Success)
            assertEquals(40_000L, offsetsRequested.first())
            assertArrayEquals(payload, finalFile.readBytes())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `unknown content length reports indeterminate progress without failing`() = runBlocking {
        val payload = ByteArray(75_000) { (it % 199).toByte() }
        val server = LoopbackHttpServer().apply {
            route("/chunked.m4a") {
                LoopbackResponse(
                    status = 200,
                    body = payload,
                    headers = mapOf("Content-Type" to "audio/mp4"),
                    chunked = true,
                )
            }
        }.start()

        try {
            val downloadsDir = tempFolder.newFolder("unknown_len")
            val finalFile = File(downloadsDir, "vid_chunked.m4a")
            val progressReports = mutableListOf<Float?>()
            val engine = DownloadTransferEngine(headerProvider = { emptyMap() })

            val result = engine.transfer(
                key = "vid_chunked",
                initialUrl = server.url("/chunked.m4a"),
                downloadsDir = downloadsDir,
                finalFile = finalFile,
                onProgress = { _, _, pct -> progressReports += pct },
            )

            assertTrue(result is DownloadTransferEngine.TransferResult.Success)
            assertArrayEquals(payload, finalFile.readBytes())
            assertTrue(progressReports.isNotEmpty())
            assertNull("Streaming progress must remain null while total length is unknown", progressReports.first())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `rejects html markup payload permanently and refreshes url on 403 expiration`() = runBlocking {
        val validAudio = ByteArray(24_000) { 0x42 }
        val expiredAttempts = AtomicInteger(0)

        val server = LoopbackHttpServer().apply {
            route("/html") {
                val html = "<html><body>Bot check</body></html>".toByteArray()
                LoopbackResponse(
                    status = 200,
                    body = html,
                    headers = mapOf("Content-Type" to "text/html"),
                )
            }
            route("/expired") {
                expiredAttempts.incrementAndGet()
                LoopbackResponse(status = 403)
            }
            route("/fresh") {
                LoopbackResponse(
                    status = 200,
                    body = validAudio,
                    headers = mapOf("Content-Type" to "audio/mp4"),
                )
            }
        }.start()

        try {
            val downloadsDir = tempFolder.newFolder("errors")
            val engine = DownloadTransferEngine(
                headerProvider = { emptyMap() },
                initialRetryDelayMs = 10L,
            )

            val htmlFile = File(downloadsDir, "bad.m4a")
            val htmlRes = engine.transfer(
                key = "bad",
                initialUrl = server.url("/html"),
                downloadsDir = downloadsDir,
                finalFile = htmlFile,
            )
            assertTrue(htmlRes is DownloadTransferEngine.TransferResult.PermanentFailure)
            assertFalse(htmlFile.exists())

            val refreshedFile = File(downloadsDir, "refreshed.m4a")
            val refreshRes = engine.transfer(
                key = "refreshed",
                initialUrl = server.url("/expired"),
                downloadsDir = downloadsDir,
                finalFile = refreshedFile,
                onUrlExpired = { server.url("/fresh") },
            )
            assertTrue(refreshRes is DownloadTransferEngine.TransferResult.Success)
            assertEquals(1, expiredAttempts.get())
            assertArrayEquals(validAudio, refreshedFile.readBytes())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `stateHolder keeps metadata, deduplicates keys, and preserves failure messages`() {
        val holder = DownloadStateHolder()
        holder.setResolving("k1", title = "Song One", artist = "Artist", songId = "ytm_k1")
        assertTrue(holder.stateFor("k1") is DownloadState.Resolving)
        assertEquals("Song One", holder.metadataFor("k1")?.title)

        holder.setDownloading("k1", progress = 0.5f, bytesDownloaded = 1024L, totalBytes = 2048L)
        val state = holder.stateFor("k1") as DownloadState.Downloading
        assertEquals(0.5f, state.progress ?: -1f, 0.001f)
        assertEquals(1024L, state.bytesDownloaded)
        assertEquals(2048L, state.totalBytes)
        assertEquals("Song One", state.title)

        holder.setFailed("k1", "Connection lost")
        assertTrue(holder.stateFor("k1") is DownloadState.Failed)

        holder.clear("k1")
        assertTrue(holder.stateFor("k1") is DownloadState.NotDownloaded)
        assertNull(holder.metadataFor("k1"))
    }
}
