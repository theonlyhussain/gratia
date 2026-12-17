package com.gratia.music.data.network

import com.gratia.music.data.model.ArtistEntity
import com.gratia.music.data.repository.ArtistImageRetryPolicy
import com.gratia.music.provider.ytmusic.innertube.InnertubeParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtistImagePolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `legacy permanent NO_IMAGE value is treated as expired so broken artists recover`() {
        val state = ArtistImageCachePolicy.evaluateCached("NO_IMAGE", nowMs = 1_000_000L)
        assertTrue(state is ArtistImageCachePolicy.CacheState.ExpiredMiss)
    }

    @Test
    fun `timestamped miss stays cached inside TTL and expires after 24 hours`() {
        val recordedAt = 10_000_000L
        val encoded = ArtistImageCachePolicy.encodeMiss(recordedAt)

        val insideTtl = ArtistImageCachePolicy.evaluateCached(
            rawValue = encoded,
            nowMs = recordedAt + 2 * 60 * 60 * 1000L,
        )
        assertTrue(insideTtl is ArtistImageCachePolicy.CacheState.FreshMiss)

        val expired = ArtistImageCachePolicy.evaluateCached(
            rawValue = encoded,
            nowMs = recordedAt + ArtistImageCachePolicy.NEGATIVE_CACHE_TTL_MS + 1L,
        )
        assertTrue(expired is ArtistImageCachePolicy.CacheState.ExpiredMiss)
    }

    @Test
    fun `existing row with empty pictureUrl retries when online and preserves custom local image`() {
        val now = 5_000_000L
        val emptyRow = ArtistEntity(name = "Arijit Singh", pictureUrl = null, localPicturePath = null)
        assertTrue(
            ArtistImageRetryPolicy.shouldFetchArtistPicture(
                existing = emptyRow,
                isRemoteAllowed = true,
                lastAttemptMs = null,
                nowMs = now,
            ),
        )

        // Within cooldown: do not spam network
        assertFalse(
            ArtistImageRetryPolicy.shouldFetchArtistPicture(
                existing = emptyRow,
                isRemoteAllowed = true,
                lastAttemptMs = now - 60_000L,
                nowMs = now,
            ),
        )

        // Custom local photo set: never overwrite or fetch
        val customRow = ArtistEntity(
            name = "Arijit Singh",
            pictureUrl = null,
            localPicturePath = "/sdcard/custom_artist.jpg",
        )
        assertFalse(
            ArtistImageRetryPolicy.shouldFetchArtistPicture(
                existing = customRow,
                isRemoteAllowed = true,
                lastAttemptMs = null,
                nowMs = now,
            ),
        )

        // Merging fetched URL preserves localPicturePath safely
        val merged = ArtistImageRetryPolicy.mergeFetchedPictureUrl(
            existing = customRow,
            fetchedUrl = "https://cdn.example/artist.jpg",
            nowMs = now,
        )
        assertNotNull(merged)
        assertEquals("/sdcard/custom_artist.jpg", merged?.localPicturePath)
        assertEquals("https://cdn.example/artist.jpg", merged?.pictureUrl)
        assertNull(ArtistImageRetryPolicy.mergeFetchedPictureUrl(emptyRow, null, now))
    }

    @Test
    fun `unreadable or expired custom local picture path no longer blocks remote artist lookup`() {
        val now = 9_000_000L
        val rowWithStaleLocal = ArtistEntity(
            name = "The Cranberries",
            pictureUrl = null,
            localPicturePath = "/sdcard/deleted_custom_cover.jpg",
        )
        assertTrue(
            ArtistImageRetryPolicy.shouldFetchArtistPicture(
                existing = rowWithStaleLocal,
                isRemoteAllowed = true,
                lastAttemptMs = null,
                nowMs = now,
                hasValidLocalPath = false,
            ),
        )

        val validFile = tempFolder.newFile("artist.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val emptyFile = tempFolder.newFile("empty.jpg")
        val missingPath = "${tempFolder.root.absolutePath}/does_not_exist.jpg"

        assertTrue(ArtistImageRetryPolicy.isLocalPictureReadable(null, validFile.absolutePath))
        assertFalse(ArtistImageRetryPolicy.isLocalPictureReadable(null, emptyFile.absolutePath))
        assertFalse(ArtistImageRetryPolicy.isLocalPictureReadable(null, missingPath))
        assertFalse(ArtistImageRetryPolicy.isLocalPictureReadable(null, ""))
    }

    @Test
    fun `InnertubeParser extracts artist artwork across header shapes and preserves top song covers`() {
        val responsiveHeaderResponse = Json.parseToJsonElement(
            """
            {
              "header": {
                "musicResponsiveHeaderRenderer": {
                  "title": {"runs": [{"text": "The Cranberries"}]},
                  "thumbnail": {
                    "musicThumbnailRenderer": {
                      "thumbnail": {
                        "thumbnails": [
                          {"url": "https://lh3.googleusercontent.com/artist_small=w226-h226-l90-rj", "width": 226, "height": 226},
                          {"url": "https://lh3.googleusercontent.com/artist_banner=w1440-h600-l90-rj", "width": 1440, "height": 600}
                        ]
                      }
                    }
                  }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "musicShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "playlistItemData": {"videoId": "6Ejga4kJUts"},
                                        "thumbnail": {
                                          "musicThumbnailRenderer": {
                                            "thumbnail": {
                                              "thumbnails": [
                                                {"url": "https://lh3.googleusercontent.com/zombie=w544-h544-l90-rj", "width": 544, "height": 544}
                                              ]
                                            }
                                          }
                                        },
                                        "flexColumns": [
                                          {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Zombie"}]}}},
                                          {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "1.2B plays"}]}}}
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnertubeParser.parseArtistPage(responsiveHeaderResponse)
        assertEquals("The Cranberries", parsed.name)
        assertEquals(
            "https://lh3.googleusercontent.com/artist_banner=w1440-h600-l90-rj",
            parsed.thumbnailUrl,
        )
        assertEquals(1, parsed.songs.size)
        assertEquals("Zombie", parsed.songs.first().title)
        assertEquals(
            "https://lh3.googleusercontent.com/zombie=w544-h544-l90-rj",
            parsed.songs.first().thumbnailUrl,
        )
    }
}
