package com.gratia.music.lyrics

import android.util.Log
import com.gratia.music.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections

/**
 * Internal structured diagnostics for Gratia's ten-provider lyrics pipeline.
 *
 * Captures per-provider attempts, statuses, durations, parsed timing modes,
 * skips/cancellations, and sanitized failure reasons without ever persisting
 * or logging full lyric bodies, cookies, secrets, or sensitive query parameters.
 */
object LyricsDiagnosticManager {
    private const val TAG = "LyricsDiagnostic"
    private const val MAX_RECENT_TRACES = 25

    data class ProviderAttemptTelemetry(
        val providerId: String,
        val providerName: String,
        val startedAtMs: Long,
        val durationMs: Long = 0L,
        val responseStatus: String? = null,
        val usable: Boolean = false,
        val parsedTimingType: String = "none",
        val failureOrRejectionReason: String? = null,
        val skipped: Boolean = false,
        val cancelled: Boolean = false,
    )

    data class LyricsLookupTrace(
        val songId: String,
        val startedAtMs: Long,
        val finishedAtMs: Long = System.currentTimeMillis(),
        val winningSourceId: String? = null,
        val winningProviderName: String? = null,
        val winningTimingType: String? = null,
        val attempts: List<ProviderAttemptTelemetry> = emptyList(),
    )

    private val _recentTraces = MutableStateFlow<List<LyricsLookupTrace>>(emptyList())
    val recentTraces: StateFlow<List<LyricsLookupTrace>> = _recentTraces.asStateFlow()

    private val tracesBySong = Collections.synchronizedMap(
        object : LinkedHashMap<String, LyricsLookupTrace>(MAX_RECENT_TRACES, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, LyricsLookupTrace>): Boolean =
                size > MAX_RECENT_TRACES
        }
    )

    fun lastTraceFor(songId: String): LyricsLookupTrace? = synchronized(tracesBySong) { tracesBySong[songId] }

    internal fun recordTrace(trace: LyricsLookupTrace) {
        synchronized(tracesBySong) {
            tracesBySong[trace.songId] = trace
            _recentTraces.value = tracesBySong.values.toList().asReversed()
        }
        if (BuildConfig.DEBUG) {
            val summary = trace.attempts.joinToString(" | ") { attempt ->
                buildString {
                    append(attempt.providerId)
                    append(":status=").append(attempt.responseStatus ?: "-")
                    append(",dur=").append(attempt.durationMs).append("ms")
                    append(",usable=").append(attempt.usable)
                    append(",timing=").append(attempt.parsedTimingType)
                    if (attempt.skipped) append(",skipped=true")
                    if (attempt.cancelled) append(",cancelled=true")
                    attempt.failureOrRejectionReason?.let { append(",reason=").append(sanitizeText(it)) }
                }
            }
            safeLogDebug(
                "lookup songId=${trace.songId} winner=${trace.winningSourceId ?: "none"} " +
                    "timing=${trace.winningTimingType ?: "none"} totalMs=${trace.finishedAtMs - trace.startedAtMs} :: $summary"
            )
        }
    }

    internal fun sanitizeText(raw: String): String {
        var sanitized = raw
        // Redact sensitive URL query parameters or bearer/cookie substrings if passed in errors.
        sanitized = sanitized.replace(
            Regex("""(?i)([?&])(accesskey|access_key|token|auth|authorization|cookie|key|api_key|apikey|secret|sig|signature|password)=([^&\s]+)"""),
            "$1$2=REDACTED",
        )
        sanitized = sanitized.replace(
            Regex("""(?i)(bearer|cookie|authorization)\s*[:=]\s*[^\s,;]+"""),
            "$1=REDACTED",
        )
        return sanitized.take(240)
    }

    internal fun clearForTest() {
        synchronized(tracesBySong) {
            tracesBySong.clear()
            _recentTraces.value = emptyList()
        }
    }

    private fun safeLogDebug(message: String) {
        runCatching { Log.d(TAG, message) }
    }

    /**
     * Manual diagnostic helper for inspecting live provider responses for a track
     * in developer builds without emitting lyric bodies.
     */
    suspend fun testAllProviders(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        videoId: String?,
        isrc: String? = null,
    ): List<ProviderAttemptTelemetry> {
        val dur = durationMs ?: 0L
        val vid = videoId?.takeIf { it.isNotBlank() }.orEmpty()
        val providers = listOf<LyricsProvider>(
            LrcRedProvider(),
            BiniLyricsProvider(),
            BetterLyricsProvider(),
            BetterLyricsPortatoProvider(),
            LyricsPlus,
            UnisonProvider(),
            YouTubeCaptionsProvider(),
            YouTubeMusicLyricsProvider(),
            KuGouProvider(),
            LRCLIBProvider(),
        )
        return providers.map { provider ->
            val startedAt = System.currentTimeMillis()
            val outcome = provider.fetchDetailed(
                LyricsFetchRequest(
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = dur,
                    isrc = isrc,
                    videoId = vid,
                )
            )
            ProviderAttemptTelemetry(
                providerId = provider.id,
                providerName = provider.name,
                startedAtMs = startedAt,
                durationMs = System.currentTimeMillis() - startedAt,
                responseStatus = outcome.httpStatus?.toString(),
                usable = outcome.result != null,
                parsedTimingType = outcome.result?.timingTypeLabel ?: "none",
                failureOrRejectionReason = outcome.rejectionReason?.let(::sanitizeText),
                skipped = outcome.skipped,
                cancelled = outcome.cancelled,
            )
        }
    }
}
