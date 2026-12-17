package com.gratia.music.lyrics

/**
 * Parser for Enhanced LRC (ELRC / A2) format.
 *
 * Handles inline word timestamps `<mm:ss.xx>`, trailing closing bare `<mm:ss.xx>`
 * stamps written by [LrcWriter.toEnhancedLrc], HTML entity decoding from SimpMusic,
 * and syllable-split word runs via [SyllableRuns].
 */
object EnhancedLrcParser {
    private val TIME_TAG_PATTERN = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]""")
    private val ELRC_WORD_PATTERN = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>""")
    private val METADATA_PATTERN = Regex("""^\[([a-zA-Z]+):(.*)\]$""")

    /**
     * Parses ELRC text into a list of [LyricLine] objects with word timing data.
     */
    fun parse(input: String): List<LyricLine> {
        val parsedRows = mutableListOf<Triple<Long, String, Long?>>()
        val rawLines = input.lines().map { it.trim() }

        for (line in rawLines) {
            if (line.isBlank()) continue
            if (METADATA_PATTERN.matches(line)) continue

            val timeTags = TIME_TAG_PATTERN.findAll(line).toList()
            if (timeTags.isEmpty()) continue

            val lastTagEnd = timeTags.last().range.last + 1
            val rawContent = line.substring(lastTagEnd)

            for (tag in timeTags) {
                val lineStartMs = parseStampMs(
                    tag.groupValues[1],
                    tag.groupValues[2],
                    tag.groupValues[3],
                ) ?: continue
                parsedRows += Triple(lineStartMs, rawContent, null)
            }
        }

        if (parsedRows.isEmpty()) return emptyList()
        val sortedRows = parsedRows.sortedBy { it.first }

        val result = mutableListOf<LyricLine>()
        for (i in sortedRows.indices) {
            val (lineStartMs, rawContent, _) = sortedRows[i]
            val nextLineStart = sortedRows.getOrNull(i + 1)?.first
            val wordMatches = ELRC_WORD_PATTERN.findAll(rawContent).toList()

            if (wordMatches.isEmpty()) {
                val cleanText = EnhancedLrc.decodeEntities(rawContent).trim()
                // Preserve empty instrumental gap lines (`[00:05.00]`) as well as non-empty lines
                result += LyricLine(
                    startMs = lineStartMs,
                    text = cleanText,
                    words = emptyList(),
                    endMs = nextLineStart,
                )
                continue
            }

            // Build timed segments preserving whitespace, treating a blank trailing `<stamp>`
            // as an explicit end timestamp rather than an extra word.
            val runs = mutableListOf<TimedRun>()
            var explicitEndMs: Long? = null

            val firstWordOffset = wordMatches.first().range.first
            if (firstWordOffset > 0) {
                val leading = EnhancedLrc.decodeEntities(rawContent.substring(0, firstWordOffset))
                if (leading.isNotBlank()) {
                    val firstStampMs = parseStampMs(
                        wordMatches.first().groupValues[1],
                        wordMatches.first().groupValues[2],
                        wordMatches.first().groupValues[3],
                    ) ?: lineStartMs
                    runs += TimedRun(
                        startMs = lineStartMs,
                        endMs = maxOf(lineStartMs, firstStampMs),
                        raw = leading,
                    )
                }
            }

            for (j in wordMatches.indices) {
                val current = wordMatches[j]
                val next = wordMatches.getOrNull(j + 1)
                val wordStartMs = parseStampMs(
                    current.groupValues[1],
                    current.groupValues[2],
                    current.groupValues[3],
                ) ?: continue

                val sliceStart = current.range.last + 1
                val sliceEnd = next?.range?.first ?: rawContent.length
                val slice = EnhancedLrc.decodeEntities(rawContent.substring(sliceStart, sliceEnd))

                if (slice.isBlank()) {
                    // Bare closing `<stamp>` (or mid-line word-end marker) closes the previous run.
                    if (next == null) {
                        explicitEndMs = maxOf(explicitEndMs ?: 0L, wordStartMs)
                    } else {
                        runs += TimedRun(startMs = wordStartMs, endMs = wordStartMs, raw = slice)
                    }
                    continue
                }

                val nextStampMs = next?.let {
                    parseStampMs(it.groupValues[1], it.groupValues[2], it.groupValues[3])
                }
                val wordEndMs = nextStampMs ?: nextLineStart ?: (wordStartMs + 2000L)
                runs += TimedRun(
                    startMs = wordStartMs,
                    endMs = maxOf(wordStartMs, wordEndMs),
                    raw = slice,
                )
            }

            val words = SyllableRuns.wordsFromRuns(runs)
            val strippedContentText = EnhancedLrc.decodeEntities(
                rawContent.replace(ELRC_WORD_PATTERN, ""),
            ).replace(Regex("\\s+"), " ").trim()
            val lineText = strippedContentText.ifEmpty {
                words.joinToString(" ") { it.text }
            }

            if (lineText.isEmpty() && words.isEmpty()) {
                result += LyricLine(
                    startMs = lineStartMs,
                    text = "",
                    words = emptyList(),
                    endMs = nextLineStart,
                )
                continue
            }

            val resolvedEndMs = explicitEndMs
                ?: words.lastOrNull()?.endMs
                ?: nextLineStart

            result += LyricLine(
                startMs = words.firstOrNull()?.let { minOf(lineStartMs, it.startMs) } ?: lineStartMs,
                text = lineText,
                words = words,
                endMs = resolvedEndMs,
            )
        }

        return result
    }

    private fun parseStampMs(minStr: String, secStr: String, fracStr: String): Long? {
        val minutes = minStr.toLongOrNull() ?: return null
        val seconds = secStr.toLongOrNull() ?: return null
        val millis = if (fracStr.isEmpty()) 0L
        else fracStr.padEnd(3, '0').take(3).toLongOrNull() ?: return null
        return (minutes * 60_000L) + (seconds * 1000L) + millis
    }
}
