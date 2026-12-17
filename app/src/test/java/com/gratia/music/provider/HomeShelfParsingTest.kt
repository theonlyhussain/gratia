package com.gratia.music.provider

import com.gratia.music.provider.ytmusic.innertube.InnertubeParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShelfParsingTest {

    @Test
    fun `parseHome preserves pageType for albums artists playlists and tracks`() {
        val raw = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [{ "text": "Recommended albums" }] }
                                }
                              },
                              "contents": [
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "OK Computer" }] },
                                    "subtitle": { "runs": [{ "text": "Album • Radiohead • 1997" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "MPREb_123",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_ALBUM"
                                          }
                                        }
                                      }
                                    },
                                    "thumbnailRenderer": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/art=w544-h544", "width": 544, "height": 544 }] }
                                      }
                                    }
                                  }
                                },
                                {
                                  "musicTwoRowItemRenderer": {
                                    "title": { "runs": [{ "text": "Radiohead" }] },
                                    "subtitle": { "runs": [{ "text": "Artist" }] },
                                    "navigationEndpoint": {
                                      "browseEndpoint": {
                                        "browseId": "UC123456",
                                        "browseEndpointContextSupportedConfigs": {
                                          "browseEndpointContextMusicConfig": {
                                            "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                          }
                                        }
                                      }
                                    },
                                    "thumbnailRenderer": {
                                      "musicThumbnailRenderer": {
                                        "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/artist=w544-h544", "width": 544, "height": 544 }] }
                                      }
                                    }
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val shelves = InnertubeParser.parseHome(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(1, shelves.size)
        val items = shelves.first().items
        assertEquals(2, items.size)
        assertEquals("MUSIC_PAGE_TYPE_ALBUM", items[0].pageType)
        assertEquals("MUSIC_PAGE_TYPE_ARTIST", items[1].pageType)
        assertTrue(items[0].thumbnailUrl?.contains("w544-h544") == true)
        assertTrue(items[1].thumbnailUrl?.contains("artist=w544-h544") == true)
    }

    @Test
    fun `parseArtistPage keeps Fans also like related artist thumbnails`() {
        val raw = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": { "runs": [{ "text": "Radiohead" }] }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicCarouselShelfRenderer": {
                              "header": {
                                "musicCarouselShelfBasicHeaderRenderer": {
                                  "title": { "runs": [{ "text": "Fans might also like" }] }
                                }
                              },
                              "contents": [{
                                "musicTwoRowItemRenderer": {
                                  "title": { "runs": [{ "text": "Thom Yorke" }] },
                                  "subtitle": { "runs": [{ "text": "1.2M subscribers" }] },
                                  "navigationEndpoint": {
                                    "browseEndpoint": {
                                      "browseId": "UC_THOM",
                                      "browseEndpointContextSupportedConfigs": {
                                        "browseEndpointContextMusicConfig": {
                                          "pageType": "MUSIC_PAGE_TYPE_ARTIST"
                                        }
                                      }
                                    }
                                  },
                                  "thumbnailRenderer": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/thom=w544-h544", "width": 544, "height": 544 }] }
                                    }
                                  }
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val page = InnertubeParser.parseArtistPage(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(1, page.sections.size)
        val related = page.sections.first().items.first()
        assertEquals("Thom Yorke", related.title)
        assertEquals("UC_THOM", related.browseId)
        assertEquals("https://lh3.googleusercontent.com/thom=w544-h544", related.thumbnailUrl)
    }
}
