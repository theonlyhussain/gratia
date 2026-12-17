package com.gratia.music.lyrics

import com.gratia.music.BuildConfig
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Shared HTTP transport, host-level `429 Retry-After` rate limiting, URL redaction,
 * and JSON serializer for Gratia's lyrics providers.
 */
private const val LYRICS_TIMEOUT_SECONDS = 6L
private const val DEFAULT_RETRY_AFTER_MS = 60_000L
private const val MAX_RETRY_AFTER_MS = 15 * 60_000L

internal val LYRICS_AGENT: String
    get() = "Gratia/${BuildConfig.VERSION_NAME} (https://github.com/theonlyhussain/gratia)"

internal val lyricsJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

private val defaultLyricsHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(LYRICS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
}

data class LyricsHttpResponse(
    val statusCode: Int,
    val body: String? = null,
    val retryAfterMs: Long? = null,
    val durationMs: Long = 0L,
    val errorReason: String? = null,
    val skippedReason: String? = null,
) {
    val isSuccessful: Boolean get() = statusCode in 200..299 && body != null
}

internal object LyricsHttp {
    private val hostCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val SENSITIVE_QUERY_KEYS = setOf(
        "accesskey",
        "access_key",
        "token",
        "auth",
        "authorization",
        "cookie",
        "key",
        "api_key",
        "apikey",
        "secret",
        "sig",
        "signature",
        "password",
    )

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var clientOverride: OkHttpClient? = null

    private val client: OkHttpClient
        get() = clientOverride ?: defaultLyricsHttpClient

    fun hostKey(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        return "${parsed.host.lowercase()}:${parsed.port}"
    }

    fun redactUrl(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        val builder = parsed.newBuilder().query(null)
        for (i in 0 until parsed.querySize) {
            val name = parsed.queryParameterName(i)
            val value = parsed.queryParameterValue(i)
            val redactedValue = if (name.lowercase() in SENSITIVE_QUERY_KEYS) "REDACTED" else value
            builder.addQueryParameter(name, redactedValue)
        }
        return builder.build().toString()
    }

    fun cooldownRemainingMs(url: String): Long {
        val until = hostCooldownUntilMs[hostKey(url)] ?: return 0L
        val remaining = until - clockMs()
        if (remaining <= 0L) {
            hostCooldownUntilMs.remove(hostKey(url), until)
            return 0L
        }
        return remaining
    }

    fun clearRateLimits() {
        hostCooldownUntilMs.clear()
    }

    internal fun parseRetryAfterMs(headerValue: String?, nowMs: Long = clockMs()): Long {
        val raw = headerValue?.trim().orEmpty()
        if (raw.isEmpty()) return DEFAULT_RETRY_AFTER_MS
        raw.toLongOrNull()?.let { seconds ->
            return (seconds * 1000L).coerceIn(0L, MAX_RETRY_AFTER_MS)
        }
        val parsedEpoch = runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()
        if (parsedEpoch != null) {
            return (parsedEpoch - nowMs).coerceIn(0L, MAX_RETRY_AFTER_MS)
        }
        return DEFAULT_RETRY_AFTER_MS
    }

    fun getDetailed(
        url: String,
        headers: Map<String, String> = emptyMap(),
        accept: String = "application/json",
    ): LyricsHttpResponse {
        val startMs = clockMs()
        val cooldown = cooldownRemainingMs(url)
        if (cooldown > 0L) {
            return LyricsHttpResponse(
                statusCode = 429,
                retryAfterMs = cooldown,
                durationMs = 0L,
                errorReason = "HTTP_429_COOLDOWN",
                skippedReason = "Rate-limited cooldown (${cooldown}ms remaining)",
            )
        }

        return try {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", LYRICS_AGENT)
                .header("Accept", accept)
            headers.forEach { (key, value) -> builder.header(key, value) }

            client.newCall(builder.build()).execute().use { response ->
                val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
                val code = response.code
                if (code == 429) {
                    val waitMs = parseRetryAfterMs(response.header("Retry-After"))
                    if (waitMs > 0L) {
                        hostCooldownUntilMs[hostKey(url)] = clockMs() + waitMs
                    }
                    return LyricsHttpResponse(
                        statusCode = 429,
                        retryAfterMs = waitMs,
                        durationMs = elapsed,
                        errorReason = "HTTP_429 (Retry-After=${waitMs}ms)",
                    )
                }
                if (!response.isSuccessful) {
                    return LyricsHttpResponse(
                        statusCode = code,
                        durationMs = elapsed,
                        errorReason = "HTTP_$code",
                    )
                }
                val body = response.body?.string()
                if (body.isNullOrBlank()) {
                    return LyricsHttpResponse(
                        statusCode = code,
                        body = null,
                        durationMs = elapsed,
                        errorReason = "EMPTY_BODY",
                    )
                }
                LyricsHttpResponse(
                    statusCode = code,
                    body = body,
                    durationMs = elapsed,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            LyricsHttpResponse(
                statusCode = -1,
                durationMs = (clockMs() - startMs).coerceAtLeast(0L),
                errorReason = t::class.simpleName ?: "NETWORK_ERROR",
            )
        }
    }
}

/** Body of a successful GET, or null for any failure / rate limit / blank response. */
internal fun lyricsGet(url: String): String? =
    LyricsHttp.getDetailed(url).takeIf { it.isSuccessful }?.body

/**
 * Authorized variant kept for optional legacy callers. Sends the provided bearer token
 * without logging or caching credential headers.
 */
internal fun lyricsGetAuthorized(url: String, bearer: String): String? =
    LyricsHttp.getDetailed(
        url = url,
        headers = mapOf(
            "Authorization" to "Bearer $bearer",
            "Origin" to "https://music.apple.com",
            "Referer" to "https://music.apple.com/",
        ),
    ).takeIf { it.isSuccessful }?.body
