package com.gratia.music.ui.lyrics

import com.gratia.music.lyrics.LyricLine
import com.gratia.music.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives a whole song through the real lyrics functions the way playback does —
 * position ticks, word boundaries, pauses, an answering vocal, the run-in and
 * the end — and asserts what the reader would see at every moment.
 *
 * Where a previous test pinned single values, this one walks the lifecycle:
 * the brightness contract at every frame of the song, the sweep's progress
 * against the playback-position formula, and the bloom's envelope inside its
 * word. Expectations are restated independently in the test rather than
 * echoing the implementation's own arithmetic.
 */
class LyricsPlaybackLifecycleTest {

    // ── The song ─────────────────────────────────────────────────────────
    //
    // Line 1 carries a breath (a pause between "light" and "the") so the
    // sweep has to creep through whitespace, and punctuation rides on the
    // word it belongs to. Line 2 has an answering vocal that runs past the
    // lead's last word and into the line beneath it — the case where two
    // lines are being sung at once.

    private val line0 = LyricLine(
        startMs = 0,
        text = "We light the evening up,",
        words = listOf(
            LyricWord(0, 400, "We"),
            LyricWord(400, 1000, "light"),
            LyricWord(1100, 1300, "the"),
            LyricWord(1300, 2300, "evening"),
            LyricWord(2300, 2700, "up,"),
        ),
        endMs = 2700,
    )

    private val line1 = LyricLine(
        startMs = 3000,
        text = "and let the skyline hum",
        words = listOf(
            LyricWord(3000, 3300, "and"),
            LyricWord(3300, 3700, "let"),
            LyricWord(3700, 3900, "the"),
            LyricWord(3900, 5000, "skyline"),
            LyricWord(5000, 5800, "hum"),
        ),
        endMs = 5800,
        background = LyricLine(
            startMs = 3500,
            text = "(oooh)",
            words = listOf(LyricWord(3500, 7500, "(oooh)")),
        ),
    )

    private val line2 = LyricLine(
        startMs = 6000,
        text = "every little light we carry",
        words = listOf(
            LyricWord(6000, 6600, "every"),
            LyricWord(6600, 7200, "little"),
            LyricWord(7200, 7800, "light"),
            LyricWord(7800, 8000, "we"),
            LyricWord(8000, 8600, "carry"),
        ),
        endMs = 8600,
    )

    private val line3 = LyricLine(
        startMs = 9000,
        text = "is brighter than the dark!",
        words = listOf(
            LyricWord(9000, 9300, "is"),
            LyricWord(9300, 10200, "brighter"),
            LyricWord(10200, 10500, "than"),
            LyricWord(10500, 10700, "the"),
            LyricWord(10700, 11400, "dark!"),
        ),
        endMs = 11400,
    )

    private val song = listOf(line0, line1, line2, line3)

    /** Every 50ms of playback, from before the first line to after the last. */
    private val timeline = generateSequence(-1_000L) { it + 50L }.takeWhile { it <= 12_000L }

    // ── Which lines the voice straddles, restated from the contract ──────

    /** The window a line is actually being sung over: its stamp to its end. */
    private fun LyricLine.window(positionMs: Long): LongRange? {
        val start = startMs
        val end = if (hasKnownEnd) computedEndMs else Long.MAX_VALUE
        return if (positionMs >= start && positionMs < end) start until end else null
    }

    // ── The group ────────────────────────────────────────────────────────

    @Test
    fun theGroupBracketsEveryLineTheVoiceStraddles() {
        timeline.forEach { positionMs ->
            val straddled = song.indices.filter { song[it].window(positionMs) != null }
            val group = activeLyricGroup(song, positionMs)

            if (straddled.isNotEmpty()) {
                // Every line under the voice is lit — and so is everything
                // sandwiched between the oldest and the newest of them.
                assertEquals("first straddled at $positionMs", straddled.first(), group.first)
                assertEquals("last straddled at $positionMs", straddled.last(), group.last)
                straddled.forEach { assertTrue("group misses $it at $positionMs", it in group) }
            } else if (song.any { it.startMs <= positionMs }) {
                // A pause holds the line just sung rather than letting go of it.
                val lastStarted = song.indexOfLast { it.startMs <= positionMs }
                assertEquals("pause should hold line $lastStarted at $positionMs", lastStarted, group.first)
                assertEquals(group.first, group.last)
            } else {
                assertTrue("the run-in has no group at $positionMs", group.isEmpty)
            }
        }
    }

    @Test
    fun theSecondVoiceKeepsBothLinesLitTogether() {
        // The answering vocal runs to 7500, past the lead line's 5800 stamp
        // and over line 2's start at 6000: both are being sung between 6000
        // and 7500, and neither may dim the other.
        (6_000L..7_450L step 50L).forEach { positionMs ->
            val group = activeLyricGroup(song, positionMs)
            assertEquals("group at $positionMs", 1, group.first)
            assertEquals("group at $positionMs", 2, group.last)
            assertTrue(1 in group)
            assertTrue(2 in group)
            assertEquals(1f, lyricRowAlpha(LyricFocusSide.Active, group.distanceTo(1)), 0f)
            assertEquals(1f, lyricRowAlpha(LyricFocusSide.Active, group.distanceTo(2)), 0f)
        }
    }

    // ── Brightness at every frame (the fade contract) ────────────────────

    @Test
    fun noVisibleLineIsEverBelowTheReadableFloorAtAnyMomentOfTheSong() {
        timeline.forEach { positionMs ->
            val group = activeLyricGroup(song, positionMs)
            song.indices.forEach { index ->
                val alpha = lyricRowAlpha(group.focusSide(index), group.distanceTo(index))
                assertTrue(
                    "line $index is unreadable at ${positionMs}ms: $alpha",
                    alpha >= 0.4f
                )
                assertTrue("line $index overflows at ${positionMs}ms: $alpha", alpha <= 1f)

                if (group.isEmpty) {
                    // The run-in: the anchor row the singing will start on is
                    // bright, everything else is upcoming but readable.
                    if (index > 0) assertTrue(alpha < 1f)
                } else if (index !in group) {
                    assertTrue(
                        "line $index shares the being-sung brightness at ${positionMs}ms",
                        alpha < 1f
                    )
                } else {
                    assertEquals("line $index is in the group at ${positionMs}ms", 1f, alpha, 0f)
                }
            }
        }
    }

    @Test
    fun theRowsFallAwayGraduallyOnBothSidesOfTheVoice() {
        // Distance by distance, never a cliff, and a row already sung never
        // dimmer than the equivalent row still to come at the same distance.
        (1..7).forEach { distance ->
            val sung = lyricRowAlpha(LyricFocusSide.Sung, distance)
            val upcoming = lyricRowAlpha(LyricFocusSide.Upcoming, distance)
            assertTrue("$sung at $distance reads as gone", sung >= 0.4f)
            assertTrue("$upcoming at $distance reads as gone", upcoming >= 0.4f)
            if (distance > 1) {
                val previousSung = lyricRowAlpha(LyricFocusSide.Sung, distance - 1)
                val previousUpcoming = lyricRowAlpha(LyricFocusSide.Upcoming, distance - 1)
                assertTrue("sung steps too far at $distance", previousSung - sung <= 0.15f)
                assertTrue("upcoming steps too far at $distance", previousUpcoming - upcoming <= 0.15f)
            }
            assertTrue(
                "the side already read is held back further than the side ahead at $distance",
                sung >= upcoming
            )
        }
    }

    // ── The sweep against the playback position ──────────────────────────

    /**
     * The playback-position formula, restated from the spec: within a word,
     * progress is the position clamped into that word's span. Before the word,
     * the reveal sits at the word's first character; between words it creeps
     * through the whitespace; past the last word the line is whole.
     */
    private fun referenceRevealed(line: LyricLine, positionMs: Long): Float {
        if (line.words.isEmpty()) {
            return if (positionMs >= line.startMs) line.text.length.toFloat() else 0f
        }
        for (index in line.words.indices) {
            val word = line.words[index]
            val start = line.text.indexOf(word.text)
            val end = start + word.text.length
            if (positionMs < word.startMs) return start.toFloat()
            if (positionMs < word.endMs) {
                val span = (word.endMs - word.startMs).coerceAtLeast(1L)
                val progress = (positionMs - word.startMs).toFloat() / span
                return start + progress * word.text.length
            }
            val next = line.words.getOrNull(index + 1) ?: break
            if (positionMs < next.startMs) {
                val gapStart = line.text.indexOf(next.text)
                val pause = (next.startMs - word.endMs).coerceAtLeast(1L)
                val progress = (positionMs - word.endMs).toFloat() / pause
                return end + progress * (gapStart - end)
            }
        }
        return line.text.length.toFloat()
    }

    @Test
    fun theSweepMatchesThePlaybackProgressFormulaEverywhere() {
        song.forEach { line ->
            timeline.filter { it >= line.startMs && it <= line.computedEndMs }
                .forEach { positionMs ->
                    val actual = line.revealedChars(positionMs)
                    val expected = referenceRevealed(line, positionMs)
                    assertEquals(
                        "sweep diverges from the formula at ${positionMs}ms on \"${line.text}\"",
                        expected, actual, 0.001f
                    )
                }
        }
    }

    @Test
    fun theSweepAtMidWordIsExactlyHalfwayThroughThatWord() {
        // progress = clamp((positionMs - wordStartMs) / (wordEndMs - wordStartMs), 0, 1)
        // sampled where clamping is a no-op, so the arithmetic itself is under test.
        val cases = listOf(
            Triple(line0, 700L, "light"),     // 400..1000, midpoint 700
            Triple(line1, 4450L, "skyline"),  // 3900..5000, midpoint 4450
            Triple(line3, 9750L, "brighter"), // 9300..10200, midpoint 9750
        )
        cases.forEach { (line, positionMs, wordText) ->
            val word = line.words.first { it.text == wordText }
            val offset = line.text.indexOf(word.text)
            val expected = offset + 0.5f * word.text.length
            assertEquals(
                "mid-word progress wrong for \"$wordText\" at ${positionMs}ms",
                expected, line.revealedChars(positionMs), 0.001f
            )
        }
    }

    @Test
    fun theSweepNeverMovesBackwardsOrOutOfItsLine() {
        song.forEach { line ->
            val samples = timeline.filter { it >= line.startMs && it <= line.computedEndMs }
            var previous = -1f
            samples.forEach { positionMs ->
                val revealed = line.revealedChars(positionMs)
                assertTrue("reveal out of bounds at ${positionMs}ms: $revealed", revealed >= 0f)
                assertTrue(
                    "reveal beyond the text at ${positionMs}ms: $revealed",
                    revealed <= line.text.length
                )
                assertTrue(
                    "reveal went backwards at ${positionMs}ms: $previous -> $revealed",
                    revealed >= previous
                )
                previous = revealed
            }
        }
    }

    @Test
    fun theSweepCreepsThroughTheBreathBetweenWords() {
        // "light" ends at 1000, "the" starts at 1100: the space between them
        // (index 8..9) fills over that hundred milliseconds rather than the
        // highlight resting on the last letter or jumping ahead.
        val beforeBreath = line0.revealedChars(1_000L)
        val duringBreath = line0.revealedChars(1_050L)
        val afterBreath = line0.revealedChars(1_100L)
        assertEquals(8f, beforeBreath, 0.001f)
        assertEquals(8.5f, duringBreath, 0.001f)
        assertEquals(9f, afterBreath, 0.001f)
    }

    // ── The bloom ────────────────────────────────────────────────────────

    @Test
    fun theGlowOnlyEverShinesOffAWordBeingHeld() {
        song.forEach { line ->
            timeline.forEach { positionMs ->
                val glow = line.glowIntensity(positionMs)
                assertTrue("glow out of range at ${positionMs}ms: $glow", glow in 0f..1f)
            }
            // Inside a held word the bloom is alight; outside every window it
            // is exactly dark, which is what keeps pauses from glowing.
            val held = line.words[1]
            val midWord = (held.startMs + held.endMs) / 2
            val alight = line.glowIntensity(midWord)
            assertTrue("the held word does not bloom at ${midWord}ms: $alight", alight > 0f)

            val beforeLine = line.glowIntensity(line.startMs - 500)
            val afterLine = line.glowIntensity(line.computedEndMs + 500)
            assertEquals("glows before its line", 0f, beforeLine, 0f)
            assertEquals("glows after its line", 0f, afterLine, 0f)
        }

        // A breath between words is dark too: at 1050 the voice is between
        // "light" and "the", nothing is held, nothing blooms.
        assertEquals(0f, line0.glowIntensity(1_050L), 0f)
    }
}
