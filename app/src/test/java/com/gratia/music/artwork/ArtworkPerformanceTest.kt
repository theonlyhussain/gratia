/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

import com.gratia.music.data.model.SongEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ArtworkPerformanceTest {

    @Test
    fun concurrentRequestsForSameTrackDeduplicateIntoSingleExternalLookup() = runBlocking {
        val networkCalls = AtomicInteger(0)
        val payload = """
            {
              "data": [
                {
                  "title": "Nights",
                  "duration": 307,
                  "artist": { "name": "Frank Ocean" },
                  "album": { "id": 999, "title": "Blonde", "cover_xl": "https://e-cdns-images.dzcdn.net/images/cover/blonde01/1000x1000-000000-80-0-0.jpg" }
                }
              ]
            }
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkCalls.incrementAndGet()
                Thread.sleep(60)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val resolver = ArtworkResolver(
            deezerProvider = DeezerArtworkProvider(fakeClient),
        )

        val spec = ArtworkRequestSpec(
            entityType = ArtworkEntityType.TRACK,
            entityId = "song_dedupe_test",
            title = "Nights",
            artist = "Frank Ocean",
            durationMs = 307_000L,
            quality = ArtworkQuality.FULL,
            allowExternalEnrichment = true,
        )

        val results = (1..12).map {
            async { resolver.resolve(spec) }
        }.awaitAll()

        assertTrue(results.all { it?.resolvedUrl?.contains("blonde01") == true })
        assertEquals(1, networkCalls.get())

        // Subsequent lookup hits resolver memory cache cleanly with zero extra network calls
        val cachedAgain = resolver.resolve(spec)
        assertNotNull(cachedAgain)
        assertEquals(1, networkCalls.get())
    }

    @Test
    fun deezerProviderRetriesOnceOn429RateLimit() = runBlocking {
        val attempts = AtomicInteger(0)
        val okPayload = """
            {
              "data": [
                {
                  "title": "Motion Sickness",
                  "duration": 229,
                  "artist": { "name": "Phoebe Bridgers" },
                  "album": { "id": 500, "title": "Stranger in the Alps", "cover_xl": "https://e-cdns-images.dzcdn.net/images/cover/sita500/1000x1000-000000-80-0-0.jpg" }
                }
              ]
            }
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val attempt = attempts.incrementAndGet()
                if (attempt == 1) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(okPayload.toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val provider = DeezerArtworkProvider(httpClient = fakeClient)
        val candidates = provider.resolveCandidates(
            ArtworkRequestSpec(
                entityType = ArtworkEntityType.TRACK,
                title = "Motion Sickness",
                artist = "Phoebe Bridgers",
                durationMs = 229_000L,
                allowExternalEnrichment = true,
            )
        )

        assertEquals(2, attempts.get())
        assertEquals(1, candidates.size)
        assertTrue(candidates.first().url.contains("sita500"))
    }

    @Test
    fun downloadArchivalCandidatesUpgrade120pxUrlsToHighResolutionBuckets() {
        val song = SongEntity(
            id = "dl_test_1",
            title = "Track",
            artist = "Artist",
            artworkUrl = "https://lh3.googleusercontent.com/coverdl=w120-h120-l90-rj",
            coverArtPath = "https://lh3.googleusercontent.com/coverdl=w120-h120-l90-rj",
        )
        val candidates = ArtworkCacheManager.archivalDownloadUrlsForSong(song)
        assertTrue(candidates.isNotEmpty())
        assertEquals("https://lh3.googleusercontent.com/coverdl=w1200-h1200-l90-rj", candidates[0])
        assertTrue(candidates.any { it.contains("w2400-h2400") })
        assertFalse(candidates.any { it.contains("w120-h120") })
    }

    @Test
    fun syncDisplayResolutionProducesPreviewPlaceholderKeyForExpandedPlayer() {
        val resolver = ArtworkResolver()
        val display = resolver.resolveSyncForDisplay(
            rawPathOrUrl = "https://lh3.googleusercontent.com/songsync=w120-h120-l90-rj",
            requestedPx = 1440,
            isOnline = true,
        )
        assertNotNull(display)
        assertEquals(1200, display!!.bucketPx)
        assertEquals("https://lh3.googleusercontent.com/songsync=w1200-h1200-l90-rj", display.dataModel)
        assertTrue(display.diskCacheKey.endsWith("#b1200"))
        assertNotNull(display.previewMemoryCacheKey)
        assertTrue(display.previewMemoryCacheKey!!.endsWith("#b544"))
    }
}
