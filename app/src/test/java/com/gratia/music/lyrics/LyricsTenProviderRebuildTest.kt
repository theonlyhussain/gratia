package com.gratia.music.lyrics

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.dao.LyricsDao
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.LyricsRepository
import com.gratia.music.testutil.LoopbackHttpServer
import com.gratia.music.testutil.LoopbackResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30], application = Application::class)
class LyricsTenProviderRebuildTest {

    private lateinit var database: GratiaDatabase
    private lateinit var lyricsDao: LyricsDao

    private val testSong = SongEntity(
        id = "dQw4w9WgXcQ",
        title = "Blinding Lights",
        artist = "The Weeknd",
        album = "After Hours",
        durationMs = 200_000L,
        providerTrackId = "dQw4w9WgXcQ",
        storageProvider = "youtube_music",
    )

    private val wordTtml = """
        <?xml version="1.0" encoding="utf-8"?>
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Word">
          <body><div>
            <p begin="27.395" end="28.960">
              <span begin="27.395" end="27.549">I </span>
              <span begin="27.549" end="27.740">been </span>
              <span begin="27.740" end="28.960">tryna</span>
            </p>
          </div></body>
        </tt>
    """.trimIndent()

    private val lineTtml = """
        <?xml version="1.0" encoding="utf-8"?>
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Line">
          <body><div>
            <p begin="27.395" end="28.960">I been tryna call</p>
            <p begin="30.180" end="32.870">I been on my own for long enough</p>
          </div></body>
        </tt>
    """.trimIndent()

    private val wordElrc = "[00:27.39]<00:27.39>I <00:27.54>been <00:27.74>tryna<00:28.96>"
    private val lineLrc = "[00:27.39]I been tryna call\n[00:30.18]I been on my own for long enough"

    @Before
    fun setup() {
        LyricsHttp.clearRateLimits()
        LyricsHttp.clockMs = { System.currentTimeMillis() }
        LyricsDiagnosticManager.clearForTest()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GratiaDatabase::class.java,
        ).allowMainThreadQueries().build()
        lyricsDao = database.lyricsDao()
    }

    @After
    fun teardown() {
        LyricsHttp.clearRateLimits()
        LyricsHttp.clockMs = { System.currentTimeMillis() }
        database.close()
    }

    @Test
    fun `default provider order strictly matches exact ten-provider sequence`() {
        val defaultNames = LyricsRepository.defaultProviders().map { it.name }
        assertEquals(
            listOf(
                "lrc.red",
                "BiniLyrics",
                "BetterLyrics",
                "BetterLyrics Portato",
                "LyricsPlus",
                "Unison",
                "YouTube captions",
                "YouTube Music",
                "KuGou",
                "LRCLIB",
            ),
            defaultNames,
        )
        assertEquals(
            listOf(
                "lrc_red",
                "binilyrics",
                "betterlyrics",
                "betterlyrics_portato",
                "lyricsplus",
                "unison",
                "youtube_captions",
                "youtube_music",
                "kugou",
                "lrclib",
            ),
            LyricsRepository.defaultProviders().map { it.id },
        )
    }

    // 1. lrc.red returns word timing -> choose lrc.red
    @Test
    fun `1 lrc red word timing wins over slower and faster lower-priority word providers`() = runBlocking {
        val providers = listOf(
            fakeWordProvider("lrc.red", "lrc_red", delayMs = 80L, payload = wordTtml, sync = SyncLevel.SYLLABLE),
            fakeWordProvider("BiniLyrics", "binilyrics", delayMs = 5L, payload = wordElrc, sync = SyncLevel.WORD),
            fakeLineProvider("LRCLIB", "lrclib", delayMs = 1L, payload = lineLrc),
        )
        val repo = repoWith(providers)
        val saved = repo.getLyrics(testSong)

        assertNotNull(saved)
        assertEquals("lrc.red", saved!!.providerName)
        assertEquals("lrc_red", saved.sourceId)
        assertEquals("syllable", saved.timingType)
        assertTrue(saved.isWordLevel)
        assertEquals(LyricsEntity.CURRENT_PIPELINE_VERSION, saved.pipelineVersion)
    }

    // 2. lrc.red returns line timing; BiniLyrics returns word timing -> choose BiniLyrics
    @Test
    fun `2 lrc red line timing yields to BiniLyrics word timing`() = runBlocking {
        val providers = listOf(
            fakeLineProvider("lrc.red", "lrc_red", delayMs = 5L, payload = lineTtml),
            fakeWordProvider("BiniLyrics", "binilyrics", delayMs = 40L, payload = wordTtml, sync = SyncLevel.SYLLABLE),
            fakeLineProvider("LRCLIB", "lrclib", delayMs = 1L, payload = lineLrc),
        )
        val repo = repoWith(providers)
        val saved = repo.getLyrics(testSong)

        assertNotNull(saved)
        assertEquals("BiniLyrics", saved!!.providerName)
        assertEquals("binilyrics", saved.sourceId)
        assertTrue(saved.isWordLevel)
    }

    // 3. Early providers return line timing; a later word-capable provider returns valid word timing -> choose word-synced
    @Test
    fun `3 early line providers deferred when later word-capable Unison returns word timing`() = runBlocking {
        val providers = listOf(
            fakeLineProvider("lrc.red", "lrc_red", payload = lineLrc),
            fakeMissProvider("BiniLyrics", "binilyrics"),
            fakeLineProvider("BetterLyrics", "betterlyrics", payload = lineLrc),
            fakeMissProvider("BetterLyrics Portato", "betterlyrics_portato"),
            fakeMissProvider("LyricsPlus", "lyricsplus"),
            fakeWordProvider("Unison", "unison", delayMs = 30L, payload = wordElrc, sync = SyncLevel.WORD),
            fakeLineProvider("YouTube captions", "youtube_captions", payload = lineLrc),
            fakeLineProvider("LRCLIB", "lrclib", payload = lineLrc),
        )
        val repo = repoWith(providers)
        val saved = repo.getLyrics(testSong)

        assertNotNull(saved)
        assertEquals("Unison", saved!!.providerName)
        assertEquals("unison", saved.sourceId)
        assertTrue(saved.isWordLevel)
    }

    // 4. All word-capable providers fail; YouTube captions return timed lines -> choose captions (even ahead of fast LRCLIB)
    @Test
    fun `4 YouTube captions wins when all word-capable providers fail`() = runBlocking {
        val captionsJson = Json.parseToJsonElement(
            """
            {
              "actions": [{
                "updateEngagementPanelAction": {
                  "content": {
                    "transcriptRenderer": {
                      "content": {
                        "transcriptSearchPanelRenderer": {
                          "body": {
                            "transcriptSegmentListRenderer": {
                              "initialSegments": [{
                                "transcriptSegmentRenderer": {
                                  "cueGroup": {
                                    "transcriptCueGroupRenderer": {
                                      "cues": [{
                                        "transcriptCueRenderer": {
                                          "cue": { "simpleText": "I been tryna call" },
                                          "startOffsetMs": "27390",
                                          "durationMs": "2790"
                                        }
                                      }]
                                    }
                                  }
                                }
                              }]
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }]
            }
            """.trimIndent(),
        ).jsonObject

        val providers = listOf(
            fakeMissProvider("lrc.red", "lrc_red"),
            fakeMissProvider("BiniLyrics", "binilyrics"),
            fakeMissProvider("BetterLyrics", "betterlyrics"),
            fakeMissProvider("BetterLyrics Portato", "betterlyrics_portato"),
            fakeMissProvider("LyricsPlus", "lyricsplus"),
            fakeMissProvider("Unison", "unison"),
            YouTubeCaptionsProvider { captionsJson },
            YouTubeMusicLyricsProvider(nextFetcher = { null }),
            fakeMissProvider("KuGou", "kugou"),
            fakeLineProvider("LRCLIB", "lrclib", payload = lineLrc),
        )
        val repo = repoWith(providers)
        val saved = repo.getLyrics(testSong)

        assertNotNull(saved)
        assertEquals("YouTube captions", saved!!.providerName)
        assertEquals("youtube_captions", saved.sourceId)
        assertEquals("line", saved.timingType)
        assertFalse(saved.isWordLevel)
        assertTrue(saved.text.contains("I been tryna call"))
    }

    // 5. YouTube captions miss; YouTube Music returns timed lines -> choose YouTube Music
    @Test
    fun `5 YouTube Music timedLyricsData wins after captions miss and rejects plain shelf`() = runBlocking {
        val nextJson = Json.parseToJsonElement(
            """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[{"tabRenderer":{"title":"Lyrics","endpoint":{"browseEndpoint":{"browseId":"MPLYt_test"}}}}]}}}}}""",
        ).jsonObject
        val mobileTimedJson = Json.parseToJsonElement(
            """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[{"lyricLine":"I've been tryna call","cueRange":{"startTimeMilliseconds":"27370","endTimeMilliseconds":"30200"}}]}}}}}}}}}""",
        ).jsonObject
        val mobilePlainJson = Json.parseToJsonElement(
            """{"contents":{"sectionListRenderer":{"contents":[{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"Plain untimed lyrics"}]}}}]}}}""",
        ).jsonObject

        // Verify plain shelf alone is rejected from timed chain
        val plainOutcome = YouTubeMusicLyricsProvider(
            nextFetcher = { nextJson },
            mobileBrowseFetcher = { _, _ -> mobilePlainJson },
            webBrowseFetcher = { _, _ -> mobilePlainJson },
        ).fetchDetailed(LyricsFetchRequest(testSong.title, testSong.artist, videoId = testSong.id))
        assertNull(plainOutcome.result)
        assertEquals("PLAIN_SHELF_REJECTED", plainOutcome.rejectionReason)

        // Now full repo picks timed YTM
        val repo = repoWith(
            listOf(
                fakeMissProvider("lrc.red", "lrc_red"),
                YouTubeCaptionsProvider { null },
                YouTubeMusicLyricsProvider(
                    nextFetcher = { nextJson },
                    mobileBrowseFetcher = { _, _ -> mobileTimedJson },
                ),
                fakeLineProvider("LRCLIB", "lrclib", payload = lineLrc),
            ),
        )
        val saved = repo.getLyrics(testSong)
        assertNotNull(saved)
        assertEquals("YouTube Music", saved!!.providerName)
        assertEquals("youtube_music", saved.sourceId)
        assertEquals("line", saved.timingType)
    }

    // 6. Only KuGou succeeds -> choose KuGou
    @Test
    fun `6 only KuGou succeeds with Base64 LRC and strips header credits`() = runBlocking {
        val decodedLrc = """
            [00:01.00]Lyrics by: Max Martin
            [00:27.39]I been tryna call
            [00:30.18]I been on my own for long enough
        """.trimIndent()
        val b64 = Base64.getEncoder().encodeToString(decodedLrc.toByteArray(StandardCharsets.UTF_8))

        LoopbackHttpServer().use { server ->
            server.route("/song") {
                LoopbackResponse(body = """{"status":1,"data":{"info":[{"hash":"abc123","duration":200,"songname":"Blinding Lights"}]}}""".toByteArray())
            }
            server.route("/search") {
                LoopbackResponse(body = """{"candidates":[{"id":"99","accesskey":"secretkey","duration":200000,"song":"Blinding Lights","singer":"The Weeknd"}]}""".toByteArray())
            }
            server.route("/download") {
                LoopbackResponse(body = """{"content":"$b64"}""".toByteArray())
            }
            server.start()

            val kugou = KuGouProvider(
                songSearchUrl = server.url("/song"),
                lyricsSearchUrl = server.url("/search"),
                lyricsDownloadUrl = server.url("/download"),
            )
            val repo = repoWith(listOf(fakeMissProvider("lrc.red", "lrc_red"), kugou))
            val saved = repo.getLyrics(testSong)

            assertNotNull(saved)
            assertEquals("KuGou", saved!!.providerName)
            assertEquals("kugou", saved.sourceId)
            assertFalse(saved.text.contains("Lyrics by:"))
            assertTrue(saved.text.contains("I been tryna call"))
        }
    }

    // 7 & 8. Only LRCLIB succeeds with synced LRC -> choose LRCLIB; plain text -> rejected from timed chain
    @Test
    fun `7 and 8 LRCLIB accepts syncedLyrics as final fallback and rejects plainLyrics`() = runBlocking {
        val plainOnlyLrcLib = LRCLIBProvider(baseUrl = "https://lrclib.net/") { url ->
            when {
                url.contains("/api/get") -> """{"trackName":"Blinding Lights","artistName":"The Weeknd","duration":200.0,"instrumental":false,"plainLyrics":"Plain line only"}"""
                else -> """[{"trackName":"Blinding Lights","artistName":"The Weeknd","duration":200.0,"instrumental":false,"plainLyrics":"Plain line only"}]"""
            }
        }
        val repoPlain = repoWith(listOf(plainOnlyLrcLib))
        assertNull(repoPlain.getLyrics(testSong.copy(id = "track_plain_only")))

        val syncedLrcLib = LRCLIBProvider(baseUrl = "https://lrclib.net/") { url ->
            when {
                url.contains("/api/get") -> """{"trackName":"Blinding Lights","artistName":"The Weeknd","duration":200.0,"instrumental":false,"plainLyrics":"Plain","syncedLyrics":"[00:27.39]I been tryna call"}"""
                else -> "[]"
            }
        }
        val repoSynced = repoWith(listOf(fakeMissProvider("lrc.red", "lrc_red"), syncedLrcLib))
        val saved = repoSynced.getLyrics(testSong)
        assertNotNull(saved)
        assertEquals("LRCLIB", saved!!.providerName)
        assertEquals("lrclib", saved.sourceId)
        assertEquals("line", saved.timingType)
    }

    // 9, 10, 11, 12. Invalid JSON / HTTP 200 empty / malformed TTML / wrong recording -> reject & continue
    @Test
    fun `9 to 12 invalid JSON, HTTP 200 empty, malformed TTML, and wrong recording fall through cleanly`() = runBlocking {
        val invalidJsonBetter = BetterLyricsProvider {
            LyricsHttpResponse(statusCode = 200, body = "{not-valid-json")
        }
        val empty200Portato = BetterLyricsPortatoProvider {
            LyricsHttpResponse(statusCode = 200, body = """{"lyrics":""}""")
        }
        val malformedTtmlUnison = UnisonProvider {
            LyricsHttpResponse(
                statusCode = 200,
                body = """{"success":true,"data":{"song":"Blinding Lights","artist":"The Weeknd","format":"ttml","syncType":"richsync","lyrics":"<tt><body><p begin=\"-5.0\">Broken"}}""",
            )
        }
        val wrongRecordingLrcRed = LrcRedProvider(baseUrl = "https://lrc.red/") {
            """{"hits":[{"isrc":"USUG12004507","title":"Blinding Lights (Remix)","artist":"The Weeknd","duration":216.0}]}"""
        }
        val validFallback = fakeLineProvider("LRCLIB", "lrclib", payload = lineLrc)

        val repo = repoWith(
            listOf(wrongRecordingLrcRed, invalidJsonBetter, empty200Portato, malformedTtmlUnison, validFallback),
        )
        val saved = repo.getLyrics(testSong)
        assertNotNull(saved)
        assertEquals("LRCLIB", saved!!.providerName)

        val trace = LyricsDiagnosticManager.lastTraceFor(testSong.id)
        assertNotNull(trace)
        assertEquals(5, trace!!.attempts.size)
        assertFalse(trace.attempts[0].usable) // lrc.red wrong recording rejected
        assertFalse(trace.attempts[1].usable) // BetterLyrics invalid json
        assertFalse(trace.attempts[2].usable) // Portato empty body
        assertFalse(trace.attempts[3].usable) // Unison malformed TTML
        assertTrue(trace.attempts[4].usable)
    }

    // 13. All providers fail -> no lyrics found without crashing or hanging
    @Test
    fun `13 all providers fail returns null cleanly without persisting placeholder`() = runBlocking {
        val repo = repoWith(
            listOf(
                fakeMissProvider("lrc.red", "lrc_red"),
                fakeMissProvider("BiniLyrics", "binilyrics"),
                fakeMissProvider("LRCLIB", "lrclib"),
            ),
        )
        assertNull(repo.getLyrics(testSong))
        assertTrue(lyricsDao.getLyricsForSong(testSong.id).isEmpty())
    }

    // 14. LyricsPlus existing mirror failover & HTTP 200 garbage validation
    @Test
    fun `14 LyricsPlus fails over across HTTP 500 and HTTP 200 invalid JSON mirrors`() = runBlocking {
        val calls = mutableListOf<String>()
        val validPayload = """
            {
              "type": "Word",
              "metadata": {"title": "Blinding Lights", "artist": "The Weeknd", "duration": 200},
              "lyrics": [{
                "time": 27395, "duration": 1500, "text": "I been tryna",
                "syllabus": [
                  {"time": 27395, "duration": 150, "text": "I "},
                  {"time": 27545, "duration": 200, "text": "been "},
                  {"time": 27745, "duration": 900, "text": "tryna"}
                ]
              }]
            }
        """.trimIndent()

        val result = LyricsPlus.fetchWithClient(
            title = testSong.title,
            artist = testSong.artist,
            album = testSong.album,
            durationMs = testSong.durationMs,
            hostsOverride = listOf(
                "https://bad1.example",
                "https://bad2.example",
                "https://good3.example",
            ),
            httpGet = { url ->
                calls += url
                when {
                    url.startsWith("https://bad1.example") -> null
                    url.startsWith("https://bad2.example") -> """{"error":"empty"}""" // HTTP 200 garbage
                    url.startsWith("https://good3.example") -> validPayload
                    else -> null
                }
            },
        )
        assertNotNull(result)
        assertEquals(3, calls.size)
        assertTrue(result!!.syncLevel.priority >= SyncLevel.WORD.priority)
        assertFalse(result.text.trim().startsWith("{"))
    }

    // 15. Cached legacy LRCLIB lyrics are revalidated after provider-chain upgrade while never downgrading word sync
    @Test
    fun `15 legacy cached LRCLIB row is upgraded when online and preserved if offline or upgrade fails`() = runBlocking {
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = testSong.id,
                text = lineLrc,
                isSynced = true,
                provider = "automatic",
                providerName = "LRCLIB",
                offsetMs = 333L,
                pipelineVersion = 0, // Pre-rebuild legacy row!
            ),
        )

        // Offline: keep legacy LRCLIB visible
        val offlineRepo = repoWith(listOf(fakeWordProvider("lrc.red", "lrc_red", payload = wordTtml, sync = SyncLevel.SYLLABLE)), online = false)
        val offlineRes = offlineRepo.getLyrics(testSong)
        assertEquals("LRCLIB", offlineRes!!.providerName)

        // Online: automatically revalidates legacy row and upgrades to word-synced lrc.red while keeping offsetMs
        val onlineRepo = repoWith(listOf(fakeWordProvider("lrc.red", "lrc_red", payload = wordTtml, sync = SyncLevel.SYLLABLE)), online = true)
        val upgraded = onlineRepo.getLyrics(testSong)
        assertNotNull(upgraded)
        assertEquals("lrc.red", upgraded!!.providerName)
        assertEquals("lrc_red", upgraded.sourceId)
        assertTrue(upgraded.isWordLevel)
        assertEquals(333L, upgraded.offsetMs)
        assertEquals(LyricsEntity.CURRENT_PIPELINE_VERSION, upgraded.pipelineVersion)

        // Force refresh returning only LINE must never downgrade existing WORD sync
        val noDowngradeRepo = repoWith(listOf(fakeLineProvider("LRCLIB", "lrclib", payload = lineLrc)), online = true)
        val afterRefresh = noDowngradeRepo.getLyrics(testSong, forceRefresh = true)
        assertEquals("lrc.red", afterRefresh!!.providerName)
        assertTrue(afterRefresh.isWordLevel)
    }

    // 17. Cancelled provider requests do not become permanent cached failures
    @Test
    fun `17 cancelled lookup leaves no failed cache entry and subsequent lookup succeeds`() = runBlocking {
        val slowWord = object : LyricsProvider {
            override val id = "lrc_red"
            override val name = "lrc.red"
            override suspend fun fetchLyrics(title: String, artist: String, album: String?, durationMs: Long?, videoId: String?): LyricsResult? {
                delay(2_000)
                return LyricsResult(wordTtml, SyncLevel.SYLLABLE, name, 95, 0L, id, "syllable")
            }
        }
        val fastWord = fakeWordProvider("lrc.red", "lrc_red", payload = wordTtml, sync = SyncLevel.SYLLABLE)

        val repoSlow = repoWith(listOf(slowWord))
        val job = async {
            repoSlow.getLyrics(testSong)
        }
        delay(40)
        job.cancel()
        runCatching { job.await() }.onFailure { assertTrue(it is CancellationException) }

        assertTrue(lyricsDao.getLyricsForSong(testSong.id).isEmpty())

        val recovered = repoWith(listOf(fastWord)).getLyrics(testSong)
        assertNotNull(recovered)
        assertEquals("lrc.red", recovered!!.providerName)
    }

    // 18. HTTP 429 honours Retry-After header + URL query redaction in diagnostics
    @Test
    fun `18 HTTP 429 honours Retry-After cooldown and diagnostics redact sensitive query keys`() = runBlocking {
        val hitCounter = AtomicInteger(0)
        var fakeClockMs = 1_000_000L
        LyricsHttp.clockMs = { fakeClockMs }

        LoopbackHttpServer().use { server ->
            server.route("/api/get") {
                val n = hitCounter.incrementAndGet()
                if (n == 1) {
                    LoopbackResponse(
                        status = 429,
                        headers = mapOf("Retry-After" to "30"),
                        body = """{"error":"rate limited"}""".toByteArray(),
                    )
                } else {
                    LoopbackResponse(
                        status = 200,
                        body = """{"trackName":"Blinding Lights","artistName":"The Weeknd","duration":200.0,"instrumental":false,"syncedLyrics":"[00:27.39]I been tryna call"}""".toByteArray(),
                    )
                }
            }
            server.route("/api/search") { LoopbackResponse(status = 404) }
            server.start()

            val provider = LRCLIBProvider(baseUrl = server.url("/"))
            val req = LyricsFetchRequest(testSong.title, testSong.artist, durationMs = testSong.durationMs)

            // 1st attempt receives 429 Retry-After: 30
            val first = provider.fetchDetailed(req)
            assertNull(first.result)
            assertEquals(429, first.httpStatus)
            assertEquals(1, hitCounter.get())

            // 2nd attempt 5s later is short-circuited by cooldown -> zero network calls!
            fakeClockMs += 5_000L
            val duringCooldown = provider.fetchDetailed(req)
            assertNull(duringCooldown.result)
            assertEquals(429, duringCooldown.httpStatus)
            assertTrue(duringCooldown.skipped)
            assertEquals(1, hitCounter.get())

            // After 31s cooldown expires -> calls server & succeeds!
            fakeClockMs += 26_000L
            val afterCooldown = provider.fetchDetailed(req)
            assertNotNull(afterCooldown.result)
            assertEquals(200, afterCooldown.httpStatus)
            assertEquals(2, hitCounter.get())
        }

        // Verify sensitive URL parameters are redacted cleanly
        val redacted = LyricsHttp.redactUrl("https://lyrics.kugou.com/download?fmt=lrc&id=1&accesskey=SUPER_SECRET_KEY&token=ABC")
        assertFalse(redacted.contains("SUPER_SECRET_KEY"))
        assertFalse(redacted.contains("=ABC"))
        assertTrue(redacted.contains("accesskey=REDACTED"))
        assertTrue(redacted.contains("token=REDACTED"))
    }

    // Extra verification: BetterLyrics Portato QRC + Unison plain/line-only TTML classification
    @Test
    fun `BetterLyrics Portato parses QRC and strips QQ credit lines while Unison enforces parsed timing`() = runBlocking {
        val qrcJson = """
            {
              "lyrics": "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<QrcInfos><LyricInfo LyricCount=\"1\"><Lyric_1 LyricType=\"1\" LyricContent=\"[ti:Blinding Lights]\n[ar:The Weeknd]\n[0,4000]Blinding(0,200) (200,100)Lights(300,300) (600,100)-(700,100) (800,100)The(900,200) (1100,100)Weeknd(1200,300)\n[4000,2000]Lyrics(4000,200) (4200,100)by:(4300,200) (4500,100)Max(4600,200)\n[27395,1565]I(27395,154) (27549,100)been(27649,250) (27899,100)tryna(27999,450)\"/></LyricInfo></QrcInfos>"
            }
        """.trimIndent()

        val portato = BetterLyricsPortatoProvider {
            LyricsHttpResponse(statusCode = 200, body = qrcJson)
        }
        val portatoOutcome = portato.fetchDetailed(LyricsFetchRequest("Blinding Lights", "The Weeknd", durationMs = 200_000L))
        assertNotNull(portatoOutcome.result)
        assertEquals("BetterLyrics Portato", portatoOutcome.result!!.providerName)
        assertTrue(portatoOutcome.result!!.syncLevel.priority >= SyncLevel.WORD.priority)
        assertFalse(portatoOutcome.result!!.text.contains("Lyrics by:"))
        assertTrue(portatoOutcome.result!!.text.contains("tryna"))

        // Unison claiming syncType=richsync but delivering line-only TTML -> classified honest LINE sync
        val unison = UnisonProvider {
            LyricsHttpResponse(
                statusCode = 200,
                body = """{"success":true,"data":{"song":"Blinding Lights","artist":"The Weeknd","format":"ttml","syncType":"richsync","lyrics":${Json.encodeToString(kotlinx.serialization.serializer(), lineTtml)}}}""",
            )
        }
        val unisonOutcome = unison.fetchDetailed(LyricsFetchRequest("Blinding Lights", "The Weeknd", durationMs = 200_000L))
        assertNotNull(unisonOutcome.result)
        assertEquals(SyncLevel.LINE, unisonOutcome.result!!.syncLevel)
        assertEquals("line", unisonOutcome.result!!.timingTypeLabel)

        // Unison syncType=plain -> rejected from timed lookup
        val unisonPlain = UnisonProvider {
            LyricsHttpResponse(
                statusCode = 200,
                body = """{"success":true,"data":{"song":"Blinding Lights","artist":"The Weeknd","format":"lrc","syncType":"plain","lyrics":"I been tryna call"}}""",
            )
        }
        val plainRes = unisonPlain.fetchDetailed(LyricsFetchRequest("Blinding Lights", "The Weeknd"))
        assertNull(plainRes.result)
        assertEquals("PLAIN_TEXT_REJECTED", plainRes.rejectionReason)
    }

    private fun repoWith(
        providers: List<LyricsProvider>,
        online: Boolean = true,
        lyricsPlusEnabled: Boolean = true,
    ): LyricsRepository = LyricsRepository(
        lyricsDao = lyricsDao,
        providers = providers,
        onlineChecker = { online },
        lyricsPlusEnabledChecker = { lyricsPlusEnabled },
    )

    private fun fakeWordProvider(
        name: String,
        id: String,
        delayMs: Long = 0L,
        payload: String,
        sync: SyncLevel = SyncLevel.WORD,
    ): LyricsProvider = object : LyricsProvider {
        override val id = id
        override val name = name
        override suspend fun fetchLyrics(title: String, artist: String, album: String?, durationMs: Long?, videoId: String?): LyricsResult? {
            if (delayMs > 0L) delay(delayMs)
            return LyricsResult(payload, sync, name, 95, 0L, id, if (sync == SyncLevel.SYLLABLE) "syllable" else "word")
        }
    }

    private fun fakeLineProvider(
        name: String,
        id: String,
        delayMs: Long = 0L,
        payload: String,
    ): LyricsProvider = object : LyricsProvider {
        override val id = id
        override val name = name
        override suspend fun fetchLyrics(title: String, artist: String, album: String?, durationMs: Long?, videoId: String?): LyricsResult? {
            if (delayMs > 0L) delay(delayMs)
            return LyricsResult(payload, SyncLevel.LINE, name, 85, 0L, id, "line")
        }
    }

    private fun fakeMissProvider(name: String, id: String): LyricsProvider = object : LyricsProvider {
        override val id = id
        override val name = name
        override suspend fun fetchLyrics(title: String, artist: String, album: String?, durationMs: Long?, videoId: String?): LyricsResult? = null
    }
}
