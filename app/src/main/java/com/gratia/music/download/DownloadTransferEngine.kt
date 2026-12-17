package com.gratia.music.download

import android.util.Log
import com.gratia.music.provider.ytmusic.innertube.PlayerClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Reliable, resumable, chunked HTTP audio transfer engine used by [DownloadWorker]
 * and directly testable in JVM unit tests without WorkManager mocks.
 *
 * Key design fixes over the legacy single-GET downloader:
 * - Reuses one shared [OkHttpClient] with connection pooling and tuned timeouts.
 * - Bounds parallel transfers via [concurrencyLimit] so queuing a whole playlist
 *   does not stampede bandwidth or trigger CDN throttling.
 * - Sends the exact [PlayerClient.mediaHeaders] expected by `googlevideo.com` URLs
 *   instead of stripping headers or rejecting valid streams on a `HEAD` probe that
 *   omits `Content-Length`.
 * - Fetches known-length streams in 2 MB `Range` chunks (avoiding YouTube's
 *   ~15 kB/s open-ended pacing) and supports byte-exact resume from `.part` + `.meta`.
 * - Falls back cleanly to continuous streaming when a host serves `200 OK` without
 *   range support or omits `Content-Length` (reporting `progress = null` honestly).
 * - Rejects HTML/JSON/XML anti-bot payloads and truncated files before promoting
 *   `.part` -> final audio file.
 */
class DownloadTransferEngine(
    private val httpClient: OkHttpClient = sharedHttpClient,
    private val headerProvider: (String) -> Map<String, String> = { url ->
        if (url.startsWith("http", ignoreCase = true)) {
            PlayerClient.forStreamUrl(url).mediaHeaders()
        } else {
            emptyMap()
        }
    },
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_BYTES,
    private val maxTransientRetries: Int = 3,
    private val initialRetryDelayMs: Long = 500L,
    private val concurrencySemaphore: Semaphore = sharedConcurrencySemaphore,
    private val freeSpaceChecker: (directory: File, requiredAdditionalBytes: Long?) -> Boolean = { dir, remaining ->
        DownloadStore.hasEnoughFreeSpace(dir, remaining)
    },
) {

    sealed interface TransferResult {
        data class Success(
            val finalFile: File,
            val totalBytes: Long,
            val contentType: String?,
        ) : TransferResult

        data class RetryableFailure(
            val message: String,
            val httpCode: Int? = null,
            val bytesSaved: Long = 0L,
        ) : TransferResult

        data class PermanentFailure(
            val message: String,
            val httpCode: Int? = null,
        ) : TransferResult
    }

    /**
     * Downloads [initialUrl] into [finalFile] via a temporary `<key>.part` file in [downloadsDir].
     *
     * [onUrlExpired] is invoked at most once per transfer if the remote CDN responds with HTTP 403/410
     * (expired signed URL), allowing seamless re-resolution from the saved byte offset.
     */
    suspend fun transfer(
        key: String,
        initialUrl: String,
        downloadsDir: File,
        finalFile: File,
        declaredTotalBytes: Long? = null,
        onProgress: (downloadedBytes: Long, totalBytes: Long?, progress: Float?) -> Unit = { _, _, _ -> },
        onUrlExpired: (suspend () -> String?)? = null,
    ): TransferResult {
        return concurrencySemaphore.withPermit {
        downloadsDir.mkdirs()
        val tempFile = File(downloadsDir, "$key.part")
        val metaFile = File(downloadsDir, "$key.meta")

        var activeUrl = initialUrl
        var refreshedUrl = false
        var knownTotal: Long? = declaredTotalBytes?.takeIf { it > 0L }
            ?: parseClenFromUrl(activeUrl)
            ?: readMetaExpectedBytes(metaFile, activeUrl)
        var detectedMime: String? = null

        var offset = if (tempFile.exists() && canResumePartial(tempFile, metaFile, knownTotal)) {
            tempFile.length()
        } else {
            tempFile.delete()
            metaFile.delete()
            0L
        }

        if (knownTotal != null && offset == knownTotal && tempFile.length() == knownTotal && offset > 0L) {
            if (promoteTempFile(tempFile, finalFile, metaFile)) {
                return@withPermit TransferResult.Success(finalFile, knownTotal, null)
            }
        }

        if (offset > 0L) {
            val initProgress = knownTotal?.let { offset.toFloat() / it }
            onProgress(offset, knownTotal, initProgress)
        }

        val initialRemaining = knownTotal?.let { (it - offset).coerceAtLeast(0L) }
        if (!freeSpaceChecker(downloadsDir, initialRemaining)) {
            return@withPermit TransferResult.PermanentFailure("Not enough free storage space")
        }

        var attempt = 0
        while (true) {
            try {
                // If total length is already known and > chunkSizeBytes, use bounded Range chunks
                // for line-rate download and clean per-chunk resume. Otherwise perform a single
                // open GET (starting from `offset` if knownTotal > 0, or 0 otherwise) so hosts
                // without Content-Length or Range support work cleanly.
                val useChunkedRange = knownTotal != null && knownTotal > 0L
                val rangeEnd = if (useChunkedRange) {
                    minOf(offset + chunkSizeBytes - 1L, knownTotal!! - 1L)
                } else {
                    null
                }

                val reqBuilder = Request.Builder().url(activeUrl)
                headerProvider(activeUrl).forEach { (k, v) -> reqBuilder.header(k, v) }
                if (useChunkedRange && rangeEnd != null) {
                    reqBuilder.header("Range", "bytes=$offset-$rangeEnd")
                }

                var shouldRefetch = false
                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val code = response.code
                    if ((code == 403 || code == 410) && !refreshedUrl && onUrlExpired != null) {
                        refreshedUrl = true
                        val fresh = onUrlExpired.invoke()
                        if (!fresh.isNullOrBlank()) {
                            activeUrl = fresh
                            knownTotal = parseClenFromUrl(fresh) ?: knownTotal
                            offset = if (canResumePartial(tempFile, metaFile, knownTotal)) {
                                tempFile.length()
                            } else {
                                tempFile.delete()
                                metaFile.delete()
                                0L
                            }
                            shouldRefetch = true
                            return@use
                        }
                    }

                    if (!response.isSuccessful) {
                        return@withPermit classifyHttpFailure(code, offset, tempFile, metaFile)
                    }

                    val mime = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                    if (!isAcceptableMediaMime(mime)) {
                        tempFile.delete()
                        metaFile.delete()
                        return@withPermit TransferResult.PermanentFailure(
                            "Invalid audio response ($mime)",
                            httpCode = code,
                        )
                    }
                    if (!mime.isNullOrBlank()) detectedMime = mime

                    val body = response.body ?: return@withPermit TransferResult.RetryableFailure(
                        "Empty response body",
                        httpCode = code,
                        bytesSaved = offset,
                    )

                    val bodyLen = body.contentLength().takeIf { it > 0L }
                    val contentRangeTotal = parseContentRangeTotal(response.header("Content-Range"))
                    val isPartial206 = code == 206

                    if (isPartial206) {
                        if (contentRangeTotal != null) {
                            knownTotal = contentRangeTotal
                        } else if (knownTotal == null && bodyLen != null) {
                            knownTotal = offset + bodyLen
                        }
                    } else {
                        // Server returned 200 OK (full body from byte 0), ignoring Range if sent.
                        if (offset > 0L) {
                            tempFile.delete()
                            offset = 0L
                        }
                        if (bodyLen != null) {
                            knownTotal = bodyLen
                        }
                    }

                    writeMeta(metaFile, expectedBytes = knownTotal, url = activeUrl)

                    val remainingAfterHeaders = knownTotal?.let { (it - offset).coerceAtLeast(0L) }
                    if (!freeSpaceChecker(downloadsDir, remainingAfterHeaders)) {
                        return@withPermit TransferResult.PermanentFailure("Not enough free storage space")
                    }

                    val append = isPartial206 && offset > 0L
                    var lastEmittedBytes = offset
                    var lastEmittedPct = knownTotal?.let { ((offset * 100L) / it).toInt() } ?: -1

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile, append).use { output ->
                            val buffer = ByteArray(STREAM_BUFFER_BYTES)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                offset += read

                                val total = knownTotal
                                val progress = total?.let { (offset.toFloat() / it).coerceIn(0f, 1f) }
                                val pct = progress?.let { (it * 100f).toInt() } ?: -1
                                if (pct != lastEmittedPct || offset - lastEmittedBytes >= PROGRESS_EMIT_BYTES || (total != null && offset >= total)) {
                                    lastEmittedPct = pct
                                    lastEmittedBytes = offset
                                    onProgress(offset, total, progress)
                                }
                            }
                            output.flush()
                        }
                    }

                    // If we asked for a bounded slice up to `rangeEnd` in 206 mode and got
                    // fewer bytes than that slice, the connection dropped mid-chunk.
                    if (isPartial206 && rangeEnd != null) {
                        val expectedAfterChunk = rangeEnd + 1L
                        if (offset < expectedAfterChunk) {
                            throw IOException("Short 206 read: expected offset $expectedAfterChunk, got $offset")
                        }
                    }

                    // If server served 200 OK with a known Content-Length and stopped short, treat as truncated.
                    if (!isPartial206 && knownTotal != null && offset != knownTotal) {
                        throw IOException("Truncated download: expected $knownTotal, got $offset")
                    }
                }

                if (shouldRefetch) {
                    attempt = 0
                    continue
                }

                // Loop continues only if we need the next 2 MB range chunk.
                val total = knownTotal
                if (total != null && total > 0L && offset < total) {
                    attempt = 0 // Chunk succeeded cleanly; reset transient failure budget
                    continue
                }

                // Transfer complete! Validate size, magic payload & integrity cleanly before promotion.
                val actualLength = tempFile.length()
                if (hasErrorMarkupHeader(tempFile)) {
                    tempFile.delete()
                    metaFile.delete()
                    return@withPermit TransferResult.PermanentFailure("Downloaded file was not audio")
                }
                if (actualLength <= 0L || (total != null && total > 0L && actualLength != total)) {
                    tempFile.delete()
                    metaFile.delete()
                    return@withPermit TransferResult.RetryableFailure(
                        "Downloaded file verification failed ($actualLength vs $total)",
                        bytesSaved = 0L,
                    )
                }

                if (!promoteTempFile(tempFile, finalFile, metaFile)) {
                    return@withPermit TransferResult.RetryableFailure(
                        "Could not finalize downloaded file",
                        bytesSaved = actualLength,
                    )
                }

                onProgress(actualLength, total ?: actualLength, 1f)
                return@withPermit TransferResult.Success(
                    finalFile = finalFile,
                    totalBytes = actualLength,
                    contentType = detectedMime,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (io: IOException) {
                // Keep partial bytes safely on disk for byte-exact resume!
                attempt++
                if (attempt > maxTransientRetries) {
                    Log.w(TAG, "Exhausted transient retries for $key at offset=$offset: ${io.message}")
                    return@withPermit TransferResult.RetryableFailure(
                        message = io.message ?: "Network connection interrupted",
                        bytesSaved = tempFile.length(),
                    )
                }
                val backoffMs = initialRetryDelayMs shl (attempt - 1).coerceAtMost(4)
                Log.d(TAG, "Transient failure for $key (attempt $attempt/$maxTransientRetries, offset=$offset), retrying in ${backoffMs}ms: ${io.message}")
                delay(backoffMs)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        TransferResult.RetryableFailure("Download aborted")
    }
    }

    private fun classifyHttpFailure(
        code: Int,
        offset: Long,
        tempFile: File,
        metaFile: File,
    ): TransferResult {
        if (code == 416) {
            // Range Not Satisfiable (stale partial length). Clear partial and retry once via WorkManager.
            tempFile.delete()
            metaFile.delete()
            return TransferResult.RetryableFailure("Range reset required (HTTP 416)", httpCode = code)
        }
        return when (code) {
            400, 401, 404, 422 -> {
                tempFile.delete()
                metaFile.delete()
                TransferResult.PermanentFailure("Audio unavailable (HTTP $code)", httpCode = code)
            }
            else -> TransferResult.RetryableFailure(
                "Server returned HTTP $code",
                httpCode = code,
                bytesSaved = offset,
            )
        }
    }

    private fun promoteTempFile(tempFile: File, finalFile: File, metaFile: File): Boolean {
        if (!tempFile.exists() || tempFile.length() <= 0L) return false
        if (finalFile.exists()) finalFile.delete()
        val moved = tempFile.renameTo(finalFile) || runCatching {
            tempFile.copyTo(finalFile, overwrite = true)
            tempFile.delete()
            true
        }.getOrDefault(false)
        if (moved && finalFile.exists() && finalFile.length() > 0L) {
            metaFile.delete()
            return true
        }
        return false
    }

    private fun canResumePartial(tempFile: File, metaFile: File, knownTotal: Long?): Boolean {
        if (!tempFile.exists() || tempFile.length() <= 0L) return false
        if (knownTotal != null && tempFile.length() > knownTotal) return false
        if (!metaFile.exists()) return false
        val props = Properties()
        runCatching { metaFile.inputStream().use(props::load) }.getOrNull() ?: return false
        val savedTotal = props.getProperty("expectedBytes")?.toLongOrNull() ?: return false
        if (knownTotal != null && savedTotal != knownTotal) return false
        return savedTotal > 0L
    }

    private fun writeMeta(metaFile: File, expectedBytes: Long?, url: String) {
        if (expectedBytes == null || expectedBytes <= 0L) return
        val props = Properties().apply {
            setProperty("expectedBytes", expectedBytes.toString())
            setProperty("urlHash", url.substringBefore('?').hashCode().toString())
        }
        runCatching {
            metaFile.outputStream().use { props.store(it, null) }
        }
    }

    private fun readMetaExpectedBytes(metaFile: File, url: String): Long? {
        if (!metaFile.exists()) return null
        val props = Properties()
        runCatching { metaFile.inputStream().use(props::load) }.getOrNull() ?: return null
        return props.getProperty("expectedBytes")?.toLongOrNull()?.takeIf { it > 0L }
    }

    companion object {
        private const val TAG = "DownloadTransferEngine"
        const val DEFAULT_CHUNK_BYTES = 2L * 1024 * 1024 // 2 MB ranges (matches ChunkedDataSource)
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_EMIT_BYTES = 64 * 1024L

        private val sharedConcurrencySemaphore = Semaphore(2)

        val sharedHttpClient: OkHttpClient by lazy {
            val dispatcher = Dispatcher().apply {
                maxRequests = 16
                maxRequestsPerHost = 4
            }
            OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build()
        }

        fun parseClenFromUrl(url: String): Long? = try {
            val query = URI(url).rawQuery ?: return null
            query.split('&')
                .asSequence()
                .mapNotNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx > 0) pair.substring(0, idx) to pair.substring(idx + 1) else null
                }
                .firstOrNull { it.first == "clen" }
                ?.second
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        }

        fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val slash = header.lastIndexOf('/')
            if (slash < 0 || slash == header.lastIndex) return null
            val rawTotal = header.substring(slash + 1).trim()
            if (rawTotal == "*") return null
            return rawTotal.toLongOrNull()?.takeIf { it > 0L }
        }

        fun isAcceptableMediaMime(mime: String?): Boolean {
            if (mime.isNullOrBlank()) return true
            val normalized = mime.substringBefore(';').trim().lowercase()
            return normalized.startsWith("audio/") ||
                normalized.startsWith("video/") ||
                normalized == "application/octet-stream" ||
                normalized == "binary/octet-stream"
        }

        private fun hasErrorMarkupHeader(file: File): Boolean {
            if (!file.exists() || file.length() <= 0L) return false
            val sample = runCatching {
                file.inputStream().use { input ->
                    val buf = ByteArray(256)
                    val read = input.read(buf)
                    if (read <= 0) "" else String(buf, 0, read, Charsets.UTF_8)
                }
            }.getOrDefault("")
            val trimmed = sample.trimStart('\uFEFF', ' ', '\t', '\r', '\n').lowercase()
            return trimmed.startsWith("<!doctype") ||
                trimmed.startsWith("<html") ||
                trimmed.startsWith("<?xml") ||
                trimmed.startsWith("{\"error\"")
        }
    }
}
