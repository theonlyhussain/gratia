/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkResolutionTest {

    @Test
    fun snapsRequestedPixelsToDiscreteCdnBuckets() {
        assertEquals(256, ArtworkQuality.snapToBucket(96))
        assertEquals(256, ArtworkQuality.snapToBucket(256))
        assertEquals(544, ArtworkQuality.snapToBucket(320))
        assertEquals(544, ArtworkQuality.snapToBucket(544))
        assertEquals(1200, ArtworkQuality.snapToBucket(1080))
        assertEquals(1200, ArtworkQuality.snapToBucket(1440))
        assertEquals(2400, ArtworkQuality.snapToBucket(2048))
    }

    @Test
    fun transformsGoogleUrlsAcrossAllTokenFormatsPreservingTailFlags() {
        val whUrl = "https://lh3.googleusercontent.com/abc123=w120-h120-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abc123=w1200-h1200-l90-rj",
            ArtworkUrlTransformer.transformForBucket(whUrl, 1200),
        )

        val avatarUrl = "https://yt3.ggpht.com/avatar456=s176-c-k-c0x00ffffff-no-rj"
        assertEquals(
            "https://yt3.ggpht.com/avatar456=s544-c-k-c0x00ffffff-no-rj",
            ArtworkUrlTransformer.transformForBucket(avatarUrl, 544),
        )

        val bareUrl = "https://lh3.googleusercontent.com/bareasset"
        assertEquals(
            "https://lh3.googleusercontent.com/bareasset=w1200-h1200-l90-rj",
            ArtworkUrlTransformer.transformForBucket(bareUrl, 1200),
        )
    }

    @Test
    fun preservesNonSquareAspectRatioForArtistHeaders() {
        val banner = "https://lh3.googleusercontent.com/banner789=w1200-h500-p-l90-rj"
        val transformed = ArtworkUrlTransformer.transformForBucket(
            rawUrl = banner,
            bucketPx = 1200,
            preserveAspectRatio = true,
        )
        assertEquals(
            "https://lh3.googleusercontent.com/banner789=w1200-h500-p-l90-rj",
            transformed,
        )

        val downscaledBanner = ArtworkUrlTransformer.transformForBucket(
            rawUrl = banner,
            bucketPx = 544,
            preserveAspectRatio = true,
        )
        assertNotNull(downscaledBanner)
        val dims = ArtworkUrlTransformer.parseDimensions(downscaledBanner)
        assertNotNull(dims)
        assertEquals(544, dims!!.first)
        assertTrue("Expected non-square height < 300, got ${dims.second}", dims.second in 200..260)
    }

    @Test
    fun multiThumbnailSelectorPrefersHighResSquareOverTinyLastOrWideFrame() {
        // Simulates malformed/unsorted array where highest-res square is NOT lastOrNull()
        val thumbnails = listOf(
            RawThumbnail("https://lh3.googleusercontent.com/art=w544-h544-l90-rj", 544, 544),
            RawThumbnail("https://lh3.googleusercontent.com/art=w120-h120-l90-rj", 120, 120),
        )
        val selected = YouTubeMusicArtworkProvider.selectBestThumbnail(thumbnails, preferSquare = true)
        assertEquals("https://lh3.googleusercontent.com/art=w544-h544-l90-rj", selected?.url)

        // Square cover art preferred over widescreen video still for album/track
        val mixed = listOf(
            RawThumbnail("https://i.ytimg.com/vi/xyz12345678/maxresdefault.jpg", 1280, 720),
            RawThumbnail("https://lh3.googleusercontent.com/square=w544-h544-l90-rj", 544, 544),
        )
        val pickedSquare = YouTubeMusicArtworkProvider.selectBestThumbnail(mixed, preferSquare = true)
        assertTrue(pickedSquare!!.isSquare)
        assertEquals("https://lh3.googleusercontent.com/square=w544-h544-l90-rj", pickedSquare.url)
    }

    @Test
    fun buildsYoutubeVideoThumbnailFallbackChainAndExtractsVideoId() {
        val raw = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oaymwE"
        assertEquals("dQw4w9WgXcQ", ArtworkUrlTransformer.extractYoutubeVideoId(raw))

        val highChain = ArtworkUrlTransformer.youtubeThumbnailCandidates(raw, 1200)
        assertTrue(highChain[0].endsWith("/maxresdefault.jpg"))
        assertTrue(highChain[1].endsWith("/hq720.jpg"))
        assertTrue(highChain.any { it.endsWith("/sddefault.jpg") })
        assertTrue(highChain.any { it.endsWith("/hqdefault.jpg") })
        assertTrue(highChain.any { it.endsWith("/mqdefault.jpg") })
    }

    @Test
    fun transformsDeezerSizesAndRejectsBlankArtistHashes() {
        val dzCover = "https://e-cdns-images.dzcdn.net/images/cover/abcdef123456/250x250-000000-80-0-0.jpg"
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/abcdef123456/1000x1000-000000-80-0-0.jpg",
            ArtworkUrlTransformer.transformForBucket(dzCover, 1200),
        )
        assertFalse(DeezerArtworkProvider.isValidDeezerCoverUrl("https://e-cdns-images.dzcdn.net/images/artist//1000x1000-000000-80-0-0.jpg"))
        assertFalse(DeezerArtworkProvider.isValidDeezerCoverUrl("https://e-cdns-images.dzcdn.net/images/artist/d41d8cd98f00b204e9800998ecf8427e/1000x1000.jpg"))
        assertTrue(DeezerArtworkProvider.isValidDeezerCoverUrl(dzCover))
    }

    @Test
    fun upgradeForBucketRaisesUndersizedUrlsWithoutDowngradingHigherExplicitTokens() {
        val low = "https://lh3.googleusercontent.com/song=w120-h120-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/song=w1200-h1200-l90-rj",
            ArtworkUrlTransformer.upgradeForBucket(low, 1200),
        )

        val alreadyHigh = "https://lh3.googleusercontent.com/song=w1200-h1200-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/song=w1200-h1200-l90-rj",
            ArtworkUrlTransformer.upgradeForBucket(alreadyHigh, 256),
        )
    }
}
