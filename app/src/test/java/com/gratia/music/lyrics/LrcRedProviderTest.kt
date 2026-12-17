package com.gratia.music.lyrics

import com.gratia.music.testutil.LoopbackHttpServer
import com.gratia.music.testutil.LoopbackResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class LrcRedProviderTest {

    private val wordTtmlFixture = """
        <?xml version="1.0" encoding="utf-8"?>
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
            <body>
                <div>
                    <p begin="00:00:10.000" end="00:00:12.500">
                        <span begin="00:00:10.000" end="00:00:10.180">E</span><span begin="00:00:10.180" end="00:00:10.450">nough </span>
                        <span begin="00:00:10.500" end="00:00:11.200">to </span>
                        <span begin="00:00:11.300" end="00:00:12.400">breathe</span>
                    </p>
                </div>
            </body>
        </tt>
    """.trimIndent()

    private val lineTtmlFixture = """
        <?xml version="1.0" encoding="utf-8"?>
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://itunes.apple.com/lyric-ttml-extensions" itunes:timing="Line">
            <body>
                <div>
                    <p begin="00:00:10.000" end="00:00:14.000">Enough to breathe</p>
                    <p begin="00:00:15.000" end="00:00:19.000">Across the quiet room</p>
                </div>
            </body>
        </tt>
    """.trimIndent()

    @Test
    fun `word-synced TTML response via search succeeds and merges syllables`() = runBlocking {
        LoopbackHttpServer().use { server ->
            server.route("/search.json") {
                LoopbackResponse(
                    status = 200,
                    body = """
                        {
                          "hits": [
                            {
                              "isrc": "USUG12400001",
                              "title": "Breathe",
                              "artist": "The Midnight",
                              "album": "Nocturnal",
                              "duration": 200.5
                            }
                          ]
                        }
                    """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                )
            }
            server.route("/s/USUG12400001.ttml") {
                LoopbackResponse(
                    status = 200,
                    body = wordTtmlFixture.toByteArray(StandardCharsets.UTF_8),
                )
            }
            server.start()

            val provider = LrcRedProvider(baseUrl = server.url("/"))
            val result = provider.fetchLyrics(
                title = "Breathe (Official Audio)",
                artist = "The Midnight - Topic",
                album = "Nocturnal",
                durationMs = 201_000L,
            )

            assertNotNull(result)
            assertEquals("lrc.red", result!!.providerName)
            assertTrue(result.syncLevel.priority >= SyncLevel.WORD.priority)

            val doc = LyricsParser.parse(result.text)
            assertTrue(doc is LyricsDocument.WordSynced)
            val sung = (doc as LyricsDocument.WordSynced).lines.filter { !it.isGap }
            assertEquals(1, sung.size)
            assertEquals(3, sung[0].words.size)
            assertEquals("Enough", sung[0].words[0].text)
            assertEquals(10_000L, sung[0].words[0].startMs)
            assertEquals(10_450L, sung[0].words[0].endMs)
        }
    }

    @Test
    fun `line-synced TTML response parses as LINE sync level`() = runBlocking {
        val provider = LrcRedProvider(baseUrl = "https://lrc.red/") { url ->
            when {
                url.endsWith("/s/GBAYE0601498.ttml") -> lineTtmlFixture
                else -> null
            }
        }

        val result = provider.fetchLyricsWithIsrc(
            title = "Breathe",
            artist = "The Midnight",
            durationMs = 200_000L,
            isrc = "GBAYE0601498",
        )

        assertNotNull(result)
        assertEquals(SyncLevel.LINE, result!!.syncLevel)
        assertEquals("lrc.red", result.providerName)
        val doc = LyricsParser.parse(result.text)
        assertTrue(doc is LyricsDocument.LineSynced)
    }

    @Test
    fun `rejects empty response, malformed JSON, and malformed TTML`() = runBlocking {
        val emptyProvider = LrcRedProvider(baseUrl = "https://lrc.red/") { "" }
        assertNull(emptyProvider.fetchLyrics("Breathe", "The Midnight", null, 200_000L, null))

        val malformedJsonProvider = LrcRedProvider(baseUrl = "https://lrc.red/") { "{broken json" }
        assertNull(malformedJsonProvider.fetchLyrics("Breathe", "The Midnight", null, 200_000L, null))

        val badTtmlProvider = LrcRedProvider(baseUrl = "https://lrc.red/") { url ->
            if (url.contains("search.json")) {
                """{"hits":[{"isrc":"USUG12400001","title":"Breathe","artist":"The Midnight","duration":200.0}]}"""
            } else {
                "<tt><body><p>unclosed broken xml"
            }
        }
        assertNull(badTtmlProvider.fetchLyrics("Breathe", "The Midnight", null, 200_000L, null))
    }

    @Test
    fun `rejects wrong song, wrong artist, substring artist collision, wrong duration, and version mismatch`() = runBlocking {
        val hits = listOf(
            // Wrong title
            LrcRedProvider.Hit("USAAA1100001", "Different Song", "Queen", null, null, 200.0),
            // Substring artist trap ("Queen" vs "Queensrÿche")
            LrcRedProvider.Hit("USAAA1100002", "Another One Bites the Dust", "Queensrÿche", null, null, 200.0),
            // Wrong duration (> 3.0s tolerance)
            LrcRedProvider.Hit("USAAA1100003", "Another One Bites the Dust", "Queen", null, null, 220.0),
            // Live version mismatch
            LrcRedProvider.Hit("USAAA1100004", "Another One Bites the Dust (Live)", "Queen", null, null, 200.5),
            // Remix version mismatch
            LrcRedProvider.Hit("USAAA1100005", "Another One Bites the Dust (Remix)", "Queen", null, null, 200.0),
            // Sped-up / Slowed mismatch
            LrcRedProvider.Hit("USAAA1100006", "Another One Bites the Dust (Sped Up)", "Queen", null, null, 200.0),
        )

        val rejected = LrcRedProvider.best(
            hits = hits,
            title = "Another One Bites the Dust",
            artist = "Queen",
            durationMs = 200_000L,
        )
        assertNull(rejected)
    }

    @Test
    fun `handles HTTP 503 unavailability and timeouts gracefully`() = runBlocking {
        LoopbackHttpServer().use { server ->
            server.route("/search.json") {
                LoopbackResponse(status = 503, body = "Service Unavailable".toByteArray())
            }
            server.start()

            val unavailable = LrcRedProvider(baseUrl = server.url("/"))
            assertNull(unavailable.fetchLyrics("Breathe", "The Midnight", null, 200_000L, null))
        }

        val slowProvider = LrcRedProvider(baseUrl = "https://lrc.red/") {
            delay(500)
            """{"hits":[]}"""
        }
        val started = System.currentTimeMillis()
        val job = launch {
            slowProvider.fetchLyrics("Breathe", "The Midnight", null, 200_000L, null)
        }
        delay(50)
        job.cancel()
        job.join()
        assertTrue(System.currentTimeMillis() - started < 400L)
    }
}
