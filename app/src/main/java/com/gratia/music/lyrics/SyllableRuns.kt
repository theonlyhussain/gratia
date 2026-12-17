package com.gratia.music.lyrics

/**
 * A single timed text fragment (a whole word or one syllable of a word), with its
 * surrounding whitespace intact so adjacent syllables can be merged back into
 * whole words without guessing word boundaries.
 *
 * Adapted from BitChord's `SyllableRuns.kt` (GPL-3.0).
 */
internal data class TimedRun(
    val startMs: Long,
    val endMs: Long,
    val raw: String,
    /**
     * Explicit indicator that this token is part of a split word even when
     * whitespace is omitted across the payload (used by some word-JSON schemas).
     */
    val isPart: Boolean? = null,
)

/**
 * Merges a sequence of timed syllable or word fragments into whole [LyricWord]s.
 *
 * Formats such as LyricsPlus `"syllabus"` and Apple TTML encode word boundaries
 * via whitespace (e.g. `"e"` + `"nough "` -> `"enough"`). Splitting on each
 * fragment instead creates stuttering word highlights across syllables.
 */
internal object SyllableRuns {

    fun wordsFromRuns(runs: List<TimedRun>, spacingIsExplicit: Boolean = false): List<LyricWord> {
        if (runs.isEmpty()) return emptyList()

        val hasPartFlags = runs.any { it.isPart != null }
        val glue = spacingIsExplicit ||
            hasPartFlags ||
            runs.any { run -> run.raw.any(Char::isWhitespace) }

        val words = ArrayList<LyricWord>(runs.size)
        val current = StringBuilder()
        var wordStart = 0L
        var wordEnd = 0L
        var previousPartContinuation = false

        fun flush() {
            if (current.isNotEmpty()) {
                val text = current.toString()
                words += LyricWord(
                    startMs = wordStart,
                    endMs = maxOf(wordStart, wordEnd),
                    text = text,
                )
            }
            current.setLength(0)
        }

        for (run in runs) {
            val content = run.raw.trim()
            if (content.isEmpty()) {
                flush()
                previousPartContinuation = false
                continue
            }

            val startsWithWhitespace = run.raw.first().isWhitespace()
            val endsWithWhitespace = run.raw.last().isWhitespace()

            val canJoinPrevious = when {
                current.isEmpty() -> false
                hasPartFlags -> previousPartContinuation
                !glue -> false
                startsWithWhitespace -> false
                current.last().isUnspacedScript() || content.first().isUnspacedScript() -> false
                else -> true
            }

            if (!canJoinPrevious) {
                flush()
            }

            if (current.isEmpty()) {
                wordStart = run.startMs
                wordEnd = run.startMs
            }

            current.append(content)
            val safeEnd = maxOf(run.startMs, run.endMs)
            wordEnd = maxOf(wordEnd, safeEnd)

            previousPartContinuation = run.isPart == true && !endsWithWhitespace
            if (hasPartFlags) {
                if (run.isPart != true || endsWithWhitespace) {
                    flush()
                    previousPartContinuation = false
                }
            } else if (!glue || endsWithWhitespace) {
                flush()
            }
        }
        flush()
        return words
    }

    private fun Char.isUnspacedScript(): Boolean =
        this in '\u3400'..'\u9FFF' || // CJK Unified Ideographs
            this in '\u3040'..'\u30FF' || // Hiragana & Katakana
            this in '\u3000'..'\u303F' || // CJK Punctuation
            this in '\uFF00'..'\uFFEF' || // Halfwidth and Fullwidth Forms
            this in '\u0E00'..'\u0E7F' // Thai
}
