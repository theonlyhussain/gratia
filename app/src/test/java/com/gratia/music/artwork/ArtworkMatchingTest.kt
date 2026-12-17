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
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkMatchingTest {

    @Test
    fun exactIsrcMatchesWithFullConfidence() {
        val result = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Blinding Lights",
            targetArtist = "The Weeknd",
            targetIsrc = "US-UG1-19-04206",
            candidateTitle = "Blinding Lights (Radio Edit)",
            candidateArtist = "The Weeknd",
            candidateIsrc = "usug11904206",
        )
        assertTrue(result.accepted)
        assertTrue(result.isrcMatched)
        assertEquals(1.0f, result.confidence, 0.001f)
    }

    @Test
    fun rejectsVersionMismatchesBetweenStudioAndRemixOrLiveOrCover() {
        val remixMismatch = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Levitating",
            targetArtist = "Dua Lipa",
            candidateTitle = "Levitating (Club Remix)",
            candidateArtist = "Dua Lipa",
        )
        assertFalse(remixMismatch.accepted)

        val liveMismatch = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Fix You",
            targetArtist = "Coldplay",
            candidateTitle = "Fix You - Live at River Plate",
            candidateArtist = "Coldplay",
        )
        assertFalse(liveMismatch.accepted)

        val karaokeMismatch = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Halo",
            targetArtist = "Beyonce",
            candidateTitle = "Halo (Karaoke Version)",
            candidateArtist = "Beyonce",
        )
        assertFalse(karaokeMismatch.accepted)

        // Matching version tags on both sides IS allowed
        val matchingRemix = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Levitating (Remix)",
            targetArtist = "Dua Lipa",
            candidateTitle = "Levitating (Club Remix)",
            candidateArtist = "Dua Lipa",
        )
        assertTrue(matchingRemix.accepted)
    }

    @Test
    fun allowsNeutralRemasterAndFeaturedArtistVariations() {
        val score = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Starboy (feat. Daft Punk)",
            targetArtist = "The Weeknd",
            targetDurationMs = 230_000L,
            candidateTitle = "Starboy (Remastered)",
            candidateArtist = "The Weeknd, Daft Punk",
            candidateDurationMs = 230_450L,
        )
        assertTrue("Expected match acceptance, reason=${score.reason}", score.accepted)
        assertTrue(score.confidence >= ArtworkTrackMatcher.TRACK_MIN_CONFIDENCE)
    }

    @Test
    fun rejectsWildDurationOrWrongArtistMismatches() {
        val durationMismatch = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Time",
            targetArtist = "Pink Floyd",
            targetDurationMs = 420_000L,
            candidateTitle = "Time",
            candidateArtist = "Pink Floyd",
            candidateDurationMs = 180_000L,
        )
        assertFalse(durationMismatch.accepted)

        val wrongArtist = ArtworkTrackMatcher.matchTrack(
            targetTitle = "Stay",
            targetArtist = "Rihanna",
            candidateTitle = "Stay",
            candidateArtist = "The Kid LAROI",
        )
        assertFalse(wrongArtist.accepted)
    }

    @Test
    fun deezerProviderSelectsBestScoredCandidateOutOfMultiResultList() = runBlocking {
        val searchPayload = """
            {
              "data": [
                {
                  "title": "Midnight City (Live Edition)",
                  "duration": 265,
                  "artist": { "name": "M83" },
                  "album": { "id": 1001, "title": "Live Concert", "cover_xl": "https://e-cdns-images.dzcdn.net/images/cover/wrong111/1000x1000-000000-80-0-0.jpg" }
                },
                {
                  "title": "Midnight City",
                  "duration": 244,
                  "artist": { "name": "M83" },
                  "album": { "id": 2002, "title": "Hurry Up, We're Dreaming", "cover_xl": "https://e-cdns-images.dzcdn.net/images/cover/right222/1000x1000-000000-80-0-0.jpg" }
                }
              ]
            }
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(searchPayload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val provider = DeezerArtworkProvider(httpClient = fakeClient)
        val candidates = provider.resolveCandidates(
            ArtworkRequestSpec(
                entityType = ArtworkEntityType.TRACK,
                title = "Midnight City",
                artist = "M83",
                album = "Hurry Up, We're Dreaming",
                durationMs = 244_000L,
                quality = ArtworkQuality.FULL,
                allowExternalEnrichment = true,
            )
        )

        assertEquals(1, candidates.size)
        assertTrue(candidates.first().url.contains("right222"))
        assertEquals(2002L, candidates.first().externalAlbumId)
    }

    @Test
    fun deezerProviderPrefersIsrcDirectEndpointWhenPresent() = runBlocking {
        var requestedUrl = ""
        val isrcPayload = """
            {
              "title": "Something About Us",
              "duration": 232,
              "isrc": "GBDUW0000053",
              "artist": { "name": "Daft Punk" },
              "album": { "id": 3003, "title": "Discovery", "cover_xl": "https://e-cdns-images.dzcdn.net/images/cover/disc999/1000x1000-000000-80-0-0.jpg" }
            }
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestedUrl = chain.request().url.toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(isrcPayload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val provider = DeezerArtworkProvider(httpClient = fakeClient)
        val candidates = provider.resolveCandidates(
            ArtworkRequestSpec(
                entityType = ArtworkEntityType.TRACK,
                title = "Something About Us",
                artist = "Daft Punk",
                isrc = "GB-DUW-00-00053",
                allowExternalEnrichment = true,
            )
        )

        assertEquals("https://api.deezer.com/track/isrc:GBDUW0000053", requestedUrl)
        assertEquals(1, candidates.size)
        assertTrue(candidates.first().isrcMatched)
        assertTrue(candidates.first().url.contains("disc999"))
    }
}
