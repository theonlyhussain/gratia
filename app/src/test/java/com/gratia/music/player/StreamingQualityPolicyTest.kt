package com.gratia.music.player

import com.gratia.music.provider.sources.SourceResolver
import com.gratia.music.provider.sources.StreamRequest
import com.gratia.music.provider.ytmusic.innertube.StreamResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingQualityPolicyTest {

    @Test
    fun `resolveForNetwork chooses Wi-Fi or mobile preference based on metered state`() {
        val metered = StreamingQualityPolicy.resolveForNetwork(
            isMetered = true,
            wifiSetting = "BEST",
            mobileSetting = "LOW",
        )
        assertEquals(StreamingQualityTier.LOW, metered)
        assertEquals(80, metered.maxKbps)

        val unmetered = StreamingQualityPolicy.resolveForNetwork(
            isMetered = false,
            wifiSetting = "BEST",
            mobileSetting = "LOW",
        )
        assertEquals(StreamingQualityTier.BEST, unmetered)
        assertEquals(Int.MAX_VALUE, unmetered.maxKbps)
    }

    @Test
    fun `fromSetting normalizes legacy and current quality keys safely`() {
        assertEquals(StreamingQualityTier.LOW, StreamingQualityTier.fromSetting("low"))
        assertEquals(StreamingQualityTier.NORMAL, StreamingQualityTier.fromSetting("MEDIUM"))
        assertEquals(StreamingQualityTier.NORMAL, StreamingQualityTier.fromSetting("NORMAL"))
        assertEquals(StreamingQualityTier.HIGH, StreamingQualityTier.fromSetting("high"))
        assertEquals(StreamingQualityTier.BEST, StreamingQualityTier.fromSetting("BEST"))
        assertEquals(StreamingQualityTier.BEST, StreamingQualityTier.fromSetting("LOSSLESS"))
        assertEquals(StreamingQualityTier.BEST, StreamingQualityTier.fromSetting(null))
    }

    @Test
    fun `StreamResolver selects highest bitrate within tier ceiling and falls back cleanly on single stream`() {
        // Multi-stream track: 48, 72, 132, 165, 256 kbps
        val bitrates = listOf(48, 72, 132, 165, 256)
        val isDirect = listOf(true, true, true, true, true)

        val lowOrder = StreamResolver.selectOrderedIndicesByQuality(
            bitrates = bitrates,
            isDirect = isDirect,
            maxKbps = StreamingQualityTier.LOW.maxKbps,
        )
        assertEquals(72, bitrates[lowOrder.first()])

        val normalOrder = StreamResolver.selectOrderedIndicesByQuality(
            bitrates = bitrates,
            isDirect = isDirect,
            maxKbps = StreamingQualityTier.NORMAL.maxKbps,
        )
        assertEquals(132, bitrates[normalOrder.first()])

        val highOrder = StreamResolver.selectOrderedIndicesByQuality(
            bitrates = bitrates,
            isDirect = isDirect,
            maxKbps = StreamingQualityTier.HIGH.maxKbps,
        )
        assertEquals(165, bitrates[highOrder.first()])

        val bestOrder = StreamResolver.selectOrderedIndicesByQuality(
            bitrates = bitrates,
            isDirect = isDirect,
            maxKbps = StreamingQualityTier.BEST.maxKbps,
        )
        assertEquals(256, bitrates[bestOrder.first()])

        // Single-stream track above LOW ceiling honestly returns that only available stream rather than failing
        val singleStreamOnly = listOf(128)
        val lowSingle = StreamResolver.selectOrderedIndicesByQuality(
            bitrates = singleStreamOnly,
            isDirect = listOf(true),
            maxKbps = StreamingQualityTier.LOW.maxKbps,
        )
        assertEquals(listOf(0), lowSingle)
    }

    @Test
    fun `underCeiling picks best candidate under maxKbps or lowest candidate above ceiling`() {
        val streams = listOf(64 to "64k", 128 to "128k", 256 to "256k")
        assertEquals("64k", StreamResolver.underCeiling(streams, 80))
        assertEquals("128k", StreamResolver.underCeiling(streams, 140))
        assertEquals("128k", StreamResolver.underCeiling(streams, 200))
        assertEquals("256k", StreamResolver.underCeiling(streams, Int.MAX_VALUE))

        // No stream <= 48 kbps: picks lowest available (64 kbps) rather than jumping straight to 256 kbps
        assertEquals("64k", StreamResolver.underCeiling(streams, 48))
    }

    @Test
    fun `SourceResolver maps BEST without dropping into LOW 96kbps cap`() {
        assertEquals(StreamRequest.Capped(96), SourceResolver.requestForNow("LOW"))
        assertEquals(StreamRequest.Capped(160), SourceResolver.requestForNow("NORMAL"))
        assertEquals(StreamRequest.Capped(200), SourceResolver.requestForNow("HIGH"))
        val bestRequest = SourceResolver.requestForNow("BEST")
        assertTrue(
            "Expected BEST to map to StreamRequest.Best or Lossless, got $bestRequest",
            bestRequest == StreamRequest.Best || bestRequest == StreamRequest.Lossless,
        )
    }
}
