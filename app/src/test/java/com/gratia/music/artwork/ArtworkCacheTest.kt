/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkCacheTest {

    @Test
    fun bucketedCacheKeysPreventSmallThumbnailsFromPoisoningExpandedPlayer() {
        val raw = "https://lh3.googleusercontent.com/coverXYZ=w120-h120-l90-rj"
        val expanded = "https://lh3.googleusercontent.com/coverXYZ=w1200-h1200-l90-rj"

        assertEquals(
            ArtworkUrlTransformer.canonicalIdentity(raw),
            ArtworkUrlTransformer.canonicalIdentity(expanded),
        )

        val rowKey = ArtworkUrlTransformer.bucketCacheKey(raw, 256)
        val cardKey = ArtworkUrlTransformer.bucketCacheKey(raw, 544)
        val playerKey = ArtworkUrlTransformer.bucketCacheKey(raw, 1200)

        assertNotEquals(rowKey, cardKey)
        assertNotEquals(rowKey, playerKey)
        assertNotEquals(cardKey, playerKey)
        assertTrue(rowKey!!.endsWith("#b256"))
        assertTrue(playerKey!!.endsWith("#b1200"))
    }

    @Test
    fun canonicalIdentityNormalizesYoutubeThumbnailVariants() {
        val mq = "https://i.ytimg.com/vi/abc123DEF45/mqdefault.jpg?sqp=-oaymwE"
        val maxres = "https://i.ytimg.com/vi/abc123DEF45/maxresdefault.jpg"
        assertEquals(
            ArtworkUrlTransformer.canonicalIdentity(mq),
            ArtworkUrlTransformer.canonicalIdentity(maxres),
        )
        assertEquals("ytimg://abc123DEF45", ArtworkUrlTransformer.canonicalIdentity(mq))
    }

    @Test
    fun higherBucketReuseAndSmallerPreviewOrderWorkDeterministically() {
        val raw = "https://lh3.googleusercontent.com/albumZ=w120-h120"

        // Small rows (256) may reuse 256, 544, 1200, or 2400
        val rowCandidates = ArtworkUrlTransformer.candidateCacheKeys(raw, 256)
        assertEquals(4, rowCandidates.size)
        assertTrue(rowCandidates[0].endsWith("#b256"))
        assertTrue(rowCandidates[2].endsWith("#b1200"))

        // Expanded player (1200) NEVER checks 256 or 544 as primary hit
        val playerCandidates = ArtworkUrlTransformer.candidateCacheKeys(raw, 1200)
        assertFalse(playerCandidates.any { it.endsWith("#b256") || it.endsWith("#b544") })
        assertTrue(playerCandidates.any { it.endsWith("#b1200") })

        // Offline/preview fallback checks strictly smaller buckets in largest-first order
        val fallbacks = ArtworkUrlTransformer.fallbackCacheKeys(raw, 1200)
        assertEquals(2, fallbacks.size)
        assertTrue(fallbacks[0].endsWith("#b544"))
        assertTrue(fallbacks[1].endsWith("#b256"))
    }

    @Test
    fun customUserCoverSourceIsNeverOverwrittenByAutomaticSync() {
        assertFalse(
            LocalArtworkProvider.shouldReplaceExisting(
                existingPath = "/nonexistent/custom.jpg",
                existingSource = "user_custom",
                newWidth = 1000,
                newHeight = 1000,
                isNewUserSelected = false,
            )
        )
        assertTrue(
            LocalArtworkProvider.shouldReplaceExisting(
                existingPath = "/nonexistent/custom.jpg",
                existingSource = "user_custom",
                newWidth = 1000,
                newHeight = 1000,
                isNewUserSelected = true,
            )
        )
    }

    @Test
    fun resolverPriorityAndCompliancePolicyAreEnforced() = runBlocking {
        assertFalse(AppleSearchCompliance.IS_ENABLED_IN_PLAYER)

        var deezerHits = 0
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                deezerHits++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"data":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val resolver = ArtworkResolver(
            deezerProvider = DeezerArtworkProvider(fakeClient),
        )

        val resolved = resolver.resolve(
            ArtworkRequestSpec(
                entityType = ArtworkEntityType.TRACK,
                entityId = "ytm_track_1",
                title = "Track",
                artist = "Artist",
                rawUrl = "https://lh3.googleusercontent.com/ytm=w120-h120-l90-rj",
                quality = ArtworkQuality.FULL,
                allowExternalEnrichment = true,
            )
        )

        assertNotNull(resolved)
        assertEquals(ArtworkSource.YOUTUBE_MUSIC, resolved!!.source)
        assertEquals("https://lh3.googleusercontent.com/ytm=w1200-h1200-l90-rj", resolved.resolvedUrl)
        // YouTube Music primary satisfied the request without unnecessary Deezer calls
        assertEquals(0, deezerHits)
    }
}
