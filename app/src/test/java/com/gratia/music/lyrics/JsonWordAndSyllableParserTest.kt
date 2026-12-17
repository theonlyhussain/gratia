package com.gratia.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonWordAndSyllableParserTest {

    @Test
    fun `millisecond timestamps stay milliseconds even when under 100000`() {
        // 25_000 ms (0:25.000) MUST remain 25_000L, never 25_000_000L.
        val json = """
            {
              "type": "Word",
              "lyrics": [
                {
                  "time": 25000,
                  "duration": 1800,
                  "text": "Hold on now",
                  "syllabus": [
                    {"time": 25000, "duration": 450, "text": "Hold "},
                    {"time": 25500, "duration": 350, "text": "on "},
                    {"time": 25900, "duration": 900, "text": "now"}
                  ]
                }
              ]
            }
        """.trimIndent()

        val lines = JsonWordLyricsParser.parse(json)
        assertEquals(1, lines.size)
        val line = lines[0]
        assertEquals(25_000L, line.startMs)
        assertEquals(26_800L, line.endMs)
        assertEquals(3, line.words.size)
        assertEquals(25_000L, line.words[0].startMs)
        assertEquals(25_450L, line.words[0].endMs)
        assertEquals(25_900L, line.words[2].startMs)
        assertEquals(26_800L, line.words[2].endMs)
    }

    @Test
    fun `Lyrically timestamp and endtime fields under 100000 remain milliseconds`() {
        val json = """
            [
              {
                "timestamp": 25000,
                "endtime": 27000,
                "text": [
                  {"text": "be", "part": true, "timestamp": 25000, "endtime": 25400},
                  {"text": "fore", "part": false, "timestamp": 25400, "endtime": 26000},
                  {"text": "dawn", "part": false, "timestamp": 26100, "endtime": 27000}
                ]
              }
            ]
        """.trimIndent()

        val lines = JsonWordLyricsParser.parse(json)
        assertEquals(1, lines.size)
        assertEquals(25_000L, lines[0].startMs)
        assertEquals(27_000L, lines[0].endMs)
        assertEquals(2, lines[0].words.size)
        assertEquals("before", lines[0].words[0].text)
        assertEquals(25_000L, lines[0].words[0].startMs)
        assertEquals(26_000L, lines[0].words[0].endMs)
        assertEquals("dawn", lines[0].words[1].text)
    }

    @Test
    fun `syllable runs merge into whole words via explicit trailing whitespace`() {
        val rawLyricsPlus = """
            {
              "metadata": {
                "title": "Close Enough",
                "artist": "Test Artist",
                "duration": 180
              },
              "lyrics": [
                {
                  "time": 12000,
                  "duration": 2200,
                  "syllabus": [
                    {"time": 12000, "duration": 220, "text": "e"},
                    {"time": 12220, "duration": 480, "text": "nough "},
                    {"time": 12800, "duration": 600, "text": "to "},
                    {"time": 13400, "duration": 300, "text": "re"},
                    {"time": 13700, "duration": 500, "text": "mem"},
                    {"time": 14200, "duration": 400, "text": "ber"}
                  ]
                }
              ]
            }
        """.trimIndent()

        // Direct structured response preserves exact end timestamp (12_700 ms) from syllable duration
        val directResponse = lyricsJson.decodeFromString<LyricsPlus.Response>(rawLyricsPlus)
        val directLines = LyricsPlus.parseResponseLines(directResponse)
        assertEquals(1, directLines.size)
        assertEquals(listOf("enough", "to", "remember"), directLines[0].words.map { it.text })
        assertEquals(12_000L, directLines[0].words[0].startMs)
        assertEquals(12_700L, directLines[0].words[0].endMs)

        val result = LyricsPlus.parseAndNormalize(
            rawJson = rawLyricsPlus,
            expectedTitle = "Close Enough",
            expectedArtist = "Test Artist",
            expectedAlbum = null,
            expectedDurationMs = 180_000L,
        )

        assertNotNull(result)
        // Must NEVER return raw JSON!
        assertFalse(result!!.text.trim().startsWith("{"))
        assertTrue(result.syncLevel.priority >= SyncLevel.WORD.priority)

        val doc = LyricsParser.parse(result.text)
        assertTrue(doc is LyricsDocument.WordSynced)
        val sung = (doc as LyricsDocument.WordSynced).lines.filter { !it.isGap }
        assertEquals(1, sung.size)
        assertEquals(listOf("enough", "to", "remember"), sung[0].words.map { it.text })
        assertEquals(12_000L, sung[0].words[0].startMs)
        assertEquals(12_800L, sung[0].words[0].endMs)
    }

    @Test
    fun `rejects reversed or negative timestamps and corrupt JSON payloads`() {
        val reversedWord = """
            [{"timestamp": 5000, "endtime": 4000, "words": [{"word": "bad", "startMs": 5000, "endMs": 4500}]}]
        """.trimIndent()
        assertTrue(JsonWordLyricsParser.parse(reversedWord).isEmpty())

        val negativeTimestamp = """
            [{"time": -100, "duration": 1000, "text": "Bad"}]
        """.trimIndent()
        assertTrue(JsonWordLyricsParser.parse(negativeTimestamp).isEmpty())

        val garbageJson = LyricsResult(
            text = """{"status":false,"message":"not found"}""",
            syncLevel = SyncLevel.SYLLABLE,
            providerName = "LyricsPlus",
            matchConfidence = 90,
            durationDifferenceMs = 0L,
        )
        assertNull(LyricsValidator.validateAndNormalizeResult(garbageJson, 180_000L))
    }

    @Test
    fun `LyricsPlus rejects mismatched metadata track or duration`() {
        val wrongArtistJson = """
            {
              "metadata": {"title": "Close Enough", "artist": "Wrong Singer", "duration": 180},
              "lyrics": [{"time": 1000, "duration": 1000, "text": "Line"}]
            }
        """.trimIndent()

        assertNull(
            LyricsPlus.parseAndNormalize(
                rawJson = wrongArtistJson,
                expectedTitle = "Close Enough",
                expectedArtist = "Right Artist",
                expectedAlbum = null,
                expectedDurationMs = 180_000L,
            ),
        )

        val wrongDurationJson = """
            {
              "metadata": {"title": "Close Enough", "artist": "Right Artist", "duration": 260},
              "lyrics": [{"time": 1000, "duration": 1000, "text": "Line"}]
            }
        """.trimIndent()

        assertNull(
            LyricsPlus.parseAndNormalize(
                rawJson = wrongDurationJson,
                expectedTitle = "Close Enough",
                expectedArtist = "Right Artist",
                expectedAlbum = null,
                expectedDurationMs = 180_000L,
            ),
        )
    }
}
