package com.gratia.music.player

import com.gratia.music.provider.sources.StreamRequest

/**
 * Authoritative network-aware streaming quality tier mapping shared across
 * settings, YouTube Music stream selection ([StreamResolver]), external source
 * resolution ([SourceResolver]), and playback diagnostics.
 *
 * Offline, local library, and permanently downloaded files never consult this policy.
 */
enum class StreamingQualityTier(
    val key: String,
    val label: String,
    val description: String,
    val maxKbps: Int,
) {
    LOW(
        key = "LOW",
        label = "Low · data saver",
        description = "Prefers data-saving streams up to ~80 kbps when available",
        maxKbps = 80,
    ),
    NORMAL(
        key = "NORMAL",
        label = "Normal",
        description = "Standard streaming up to ~140 kbps",
        maxKbps = 140,
    ),
    HIGH(
        key = "HIGH",
        label = "High",
        description = "High-bitrate audio up to ~200 kbps",
        maxKbps = 200,
    ),
    BEST(
        key = "BEST",
        label = "Best available",
        description = "Highest bitrate exposed by the source for each track",
        maxKbps = Int.MAX_VALUE,
    );

    fun toSourceStreamRequest(canServeLossless: Boolean): StreamRequest = when (this) {
        LOW -> StreamRequest.Capped(96)
        NORMAL -> StreamRequest.Capped(160)
        HIGH -> StreamRequest.Capped(200)
        BEST -> if (canServeLossless) StreamRequest.Lossless else StreamRequest.Best
    }

    companion object {
        fun fromSetting(raw: String?): StreamingQualityTier = when (raw?.trim()?.uppercase()) {
            "LOW" -> LOW
            "NORMAL", "MEDIUM" -> NORMAL
            "HIGH" -> HIGH
            // Without a lossless provider, LOSSLESS resolves cleanly to BEST without failing.
            "BEST", "LOSSLESS" -> BEST
            else -> BEST
        }
    }
}

object StreamingQualityPolicy {
    fun resolveForNetwork(
        isMetered: Boolean,
        wifiSetting: String?,
        mobileSetting: String?,
    ): StreamingQualityTier {
        val raw = if (isMetered) mobileSetting else wifiSetting
        return StreamingQualityTier.fromSetting(raw)
    }
}
