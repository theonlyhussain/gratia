package com.gratia.music.lyrics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Canonical unwrapper and QRC/LRC/TTML decoder for provider wire responses.
 *
 * Adapted from BitChord (`ProviderLyrics.kt`, GNU GPL-3.0) with strict validation so
 * error payloads, raw JSON envelopes, plain text, instrumental placeholders, and
 * unparseable XML/TTML never enter the timed-lyrics cache or renderer.
 */
object ProviderLyrics {

    private val CONTENT_KEYS = listOf(
        "ttml",
        "ttmlContent",
        "lyrics",
        "lrc",
        "syncedLyrics",
        "content",
        "text",
        "lyric",
        "line",
        "lines",
        "data",
        "result",
        "response",
    )

    private val INSTRUMENTAL_REGEX = Regex("""纯音乐.*欣赏""")

    data class ParsedTimedContent(
        val lines: List<LyricLine>,
        val canonicalText: String,
        val syncLevel: SyncLevel,
        val formatLabel: String,
    )

    /**
     * Unwraps up to nested JSON envelopes (`{"ttml": ...}`, `{"lyrics": ...}`, etc.),
     * rejects explicit error responses, strips markdown code fences, and unescapes XML
     * TTML entities when a host escaped `<tt>` tags inside JSON.
     */
    internal fun unwrap(raw: String): String? {
        var value = raw.replace("\uFEFF", "").trim()
        if (value.startsWith("```")) {
            value = value.lineSequence().drop(1).toList()
                .let { lines -> if (lines.lastOrNull()?.trim() == "```") lines.dropLast(1) else lines }
                .joinToString("\n").trim()
        }
        if (value.isBlank()) return null

        val looksJsonObject = value.startsWith("{")
        val looksJsonArray = value.startsWith("[{") ||
            value.startsWith("[\"") ||
            value.startsWith("[[") ||
            value == "[]"
        val parsedJson = if (looksJsonObject || looksJsonArray) {
            runCatching { lyricsJson.parseToJsonElement(value) }.getOrNull()
                ?: return null // Malformed JSON payload must be treated as miss, not text!
        } else null

        val unwrapped = if (parsedJson != null) {
            extract(parsedJson)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        } else {
            value
        }

        val cleaned = unescapeTtml(unwrapped)
        // Reject textual error banners like "Lyrics not found" from misbehaving gateways.
        if (cleaned.lineSequence().take(3).any { line ->
                line.trim().matches(Regex("""(?i)\b(?:lyrics?\s+(?:not\s+found|unavailable)|not\s+found|error)\b[.!]*"""))
            }
        ) {
            return null
        }
        return cleaned
    }

    private fun extract(element: JsonElement): String? {
        return when (element) {
            JsonNull -> null
            is JsonPrimitive -> if (element.isString) {
                val text = element.content.trim()
                val looksJson = text.startsWith("{") || text.startsWith("[")
                if (looksJson) {
                    val nested = runCatching { lyricsJson.parseToJsonElement(text) }.getOrNull()
                        ?: return null
                    if (nested !is JsonPrimitive) extract(nested) else text
                } else {
                    text
                }
            } else null
            is JsonArray -> element.mapNotNull(::extract).joinToString("\n").takeIf { it.isNotBlank() }
            is JsonObject -> {
                val isError = element["isError"]?.toString() == "true" ||
                    element["ok"]?.toString() == "false" ||
                    element["success"]?.toString() == "false" ||
                    element["error"]?.let { it !is JsonNull && it.toString() !in setOf("false", "\"\"") } == true
                if (isError) return null

                CONTENT_KEYS.asSequence().mapNotNull { key -> element[key]?.let(::extract) }.firstOrNull()
                    ?: (element["metadata"] as? JsonObject)?.let(::extract)
                    ?: element["words"]?.let(::extract)
            }
        }
    }

    internal fun unescapeTtml(value: String): String =
        if (value.contains("&lt;tt", ignoreCase = true) || value.contains("&lt;?xml", ignoreCase = true)) {
            value.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
        } else {
            value
        }

    /**
     * Parses timed lyrics strictly: returns `null` for plain text, empty results,
     * malformed XML/QRC/JSON, negative/corrupted timestamps, or instrumental placeholders.
     */
    fun parseTimed(
        raw: String,
        expectedDurationMs: Long? = null,
        expectedTitle: String? = null,
        expectedArtist: String? = null,
    ): ParsedTimedContent? {
        val content = unwrap(raw) ?: return null
        if (isInstrumentalText(content)) return null

        val trimmedStart = content.trimStart()
        val isTtml = content.contains(Regex("""<tt(?:\s|>)""", RegexOption.IGNORE_CASE)) ||
            content.contains("http://www.w3.org/ns/ttml", ignoreCase = true)

        if (isTtml) {
            val parsed = TtmlLyrics.parse(content)
            val sung = parsed.filter { !it.isGap && it.text.isNotBlank() }
            if (sung.isEmpty() || isInstrumentalLines(sung)) return null
            if (!LyricsValidator.validateLines(parsed, expectedDurationMs)) return null
            val hasWords = sung.any { it.isWordSynced }
            val sync = if (hasWords) classifyWordSync(parsed) else SyncLevel.LINE
            return ParsedTimedContent(
                lines = parsed,
                canonicalText = content,
                syncLevel = sync,
                formatLabel = "TTML",
            )
        }

        if (KaraokeLrc.looksLike(content)) {
            val rawLines = KaraokeLrc.parse(content)
            val cleanedLines = stripLeadingBannerCredits(rawLines, expectedTitle, expectedArtist)
            val sung = cleanedLines.filter { !it.isGap && it.text.isNotBlank() }
            if (sung.isEmpty() || isInstrumentalLines(sung)) return null
            if (!LyricsValidator.validateLines(cleanedLines, expectedDurationMs)) return null
            val hasWords = sung.any { it.isWordSynced }
            val canonical = if (hasWords) {
                cleanedLines.filter { !it.isGap }.toEnhancedLrc()
            } else {
                cleanedLines.filter { !it.isGap }.toLrc()
            }
            if (canonical.isBlank()) return null
            val sync = if (hasWords) classifyWordSync(cleanedLines) else SyncLevel.LINE
            return ParsedTimedContent(
                lines = cleanedLines,
                canonicalText = canonical,
                syncLevel = sync,
                formatLabel = if (hasWords) "QRC" else "LRC",
            )
        }

        // Reject arbitrary non-TTML XML (<html, <error>, <QrcInfos> with empty LyricContent, etc.)
        if (trimmedStart.startsWith("<")) return null

        val elrc = EnhancedLrcParser.parse(content)
        val elrcSung = elrc.filter { !it.isGap && it.text.isNotBlank() }
        if (elrcSung.isNotEmpty() && !isInstrumentalLines(elrcSung) && elrcSung.any { it.words.isNotEmpty() }) {
            if (!LyricsValidator.validateLines(elrc, expectedDurationMs)) return null
            val canonical = elrc.filter { !it.isGap }.toEnhancedLrc()
            if (canonical.isBlank()) return null
            return ParsedTimedContent(
                lines = elrc,
                canonicalText = canonical,
                syncLevel = classifyWordSync(elrc),
                formatLabel = "ELRC",
            )
        }

        val lrc = LrcLib.parseLrc(content)
        val lrcSung = lrc.filter { !it.isGap && it.text.isNotBlank() }
        if (lrcSung.isNotEmpty() && !isInstrumentalLines(lrcSung)) {
            // Ensure real timed stamps exist (not a dummy `[00:00.00]` wrapper on plain lines)
            val hasMeaningfulTiming = lrcSung.size == 1 || lrcSung.any { it.timeMs > 0L || it.endMs != null || it.isWordSynced }
            if (!hasMeaningfulTiming) return null
            if (!LyricsValidator.validateLines(lrc, expectedDurationMs)) return null
            val canonical = lrc.filter { !it.isGap }.toLrc()
            if (canonical.isBlank()) return null
            return ParsedTimedContent(
                lines = lrc,
                canonicalText = canonical,
                syncLevel = SyncLevel.LINE,
                formatLabel = "LRC",
            )
        }

        return null
    }

    internal fun classifyWordSync(lines: List<LyricLine>): SyncLevel {
        val hasSubWord = lines.any { line ->
            line.words.size > 1 && line.words.any { word -> (word.endMs - word.startMs) in 1..299 }
        }
        return if (hasSubWord) SyncLevel.SYLLABLE else SyncLevel.WORD
    }

    internal fun isInstrumentalText(raw: String): Boolean {
        val nonEmpty = raw.lineSequence()
            .map { it.replace(Regex("""\[\d{1,3}:\d{2}[.:]\d{2,3}]"""), "").trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return nonEmpty.isNotEmpty() && nonEmpty.all { INSTRUMENTAL_REGEX.containsMatchIn(it) }
    }

    internal fun isInstrumentalLines(lines: List<LyricLine>): Boolean {
        val sung = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        return sung.isNotEmpty() && sung.all { INSTRUMENTAL_REGEX.containsMatchIn(it) }
    }

    internal fun stripLeadingBannerCredits(
        lines: List<LyricLine>,
        expectedTitle: String?,
        expectedArtist: String?,
    ): List<LyricLine> {
        if (lines.size <= 2) return lines
        val creditPattern = Regex(
            """^(?:lyrics\s*by|composed\s*by|arranged\s*by|written\s*by|producer|produced\s*by|词|曲|编曲|作词|作曲|制作|演唱)\s*[:：].+$""",
            RegexOption.IGNORE_CASE,
        )
        var startIndex = 0
        val headCheckCount = minOf(8, lines.size - 1)
        val normTitle = expectedTitle?.let { LyricsMatching.normalized(LyricsMatching.coreTitle(it)) }.orEmpty()
        val normArtist = expectedArtist?.let { LyricsMatching.normalized(it) }.orEmpty()
        for (i in 0 until headCheckCount) {
            val txt = lines[i].text.trim()
            val isCredit = creditPattern.matches(txt)
            val isTitleArtistBanner = txt.contains(" - ") &&
                normTitle.isNotEmpty() &&
                normArtist.isNotEmpty() &&
                LyricsMatching.normalized(txt).contains(normTitle) &&
                LyricsMatching.normalized(txt).contains(normArtist)
            if (isCredit || isTitleArtistBanner) {
                startIndex = i + 1
            } else {
                break
            }
        }
        return if (startIndex in 1 until lines.size) lines.drop(startIndex) else lines
    }
}

/**
 * QQ Music QRC & NetEase YRC karaoke format parser:
 * `[lineStartMs,lineDurationMs]word(wordStartMs,wordDurMs)...` or
 * `[lineStartMs,lineDurationMs](wordStartMs,wordDurMs)word...`.
 */
object KaraokeLrc {
    private val LINE = Regex("""^\[(\d{1,8}),(\d{1,8})](.*)$""")
    private val PREFIX_WORD = Regex("""\((\d{1,8}),(\d{1,8})(?:,\d{1,8})?\)([^()]*)""")
    private val SUFFIX_WORD = Regex("""([^()]*)\((\d{1,8}),(\d{1,8})(?:,\d{1,8})?\)""")
    private val WORD_TIME = Regex("""\(\d{1,8},\d{1,8}(?:,\d{1,8})?\)""")
    private val CONTENT_ATTR = Regex("""LyricContent\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)

    fun looksLike(raw: String): Boolean = extractLyricContent(raw).lineSequence().any { line ->
        LINE.matchEntire(line.trim())?.groupValues?.get(3)?.let { body ->
            PREFIX_WORD.containsMatchIn(body) || SUFFIX_WORD.containsMatchIn(body)
        } == true
    }

    fun parse(raw: String): List<LyricLine> {
        val rows = extractLyricContent(raw).lineSequence().mapNotNull { source ->
            val match = LINE.matchEntire(source.trim()) ?: return@mapNotNull null
            val lineStart = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val lineDuration = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
            if (lineStart < 0L || lineDuration < 0L) return@mapNotNull null
            val body = match.groupValues[3]
            val prefixedRuns = PREFIX_WORD.findAll(body).mapNotNull { word ->
                timedRunOrNull(word.groupValues[3], word.groupValues[1], word.groupValues[2])
            }.toList()
            val suffixedRuns = SUFFIX_WORD.findAll(body).mapNotNull { word ->
                timedRunOrNull(word.groupValues[1], word.groupValues[2], word.groupValues[3])
            }.toList()
            val prefixed = SyllableRuns.wordsFromRuns(prefixedRuns)
            val suffixed = SyllableRuns.wordsFromRuns(suffixedRuns)
            val words = if (prefixed.sumOf { it.text.length } >= suffixed.sumOf { it.text.length }) prefixed else suffixed
            val cleanText = decodeXmlEntities(body.replace(WORD_TIME, "")).trim()
            if (cleanText.isEmpty()) return@mapNotNull null
            val lineEnd = (lineStart + lineDuration).takeIf { lineDuration > 0L }
            if (words.isEmpty()) {
                LyricLine(startMs = lineStart, text = cleanText, endMs = lineEnd)
            } else {
                LyricLine(
                    startMs = minOf(lineStart, words.first().startMs),
                    text = cleanText,
                    words = words,
                    endMs = lineEnd,
                )
            }
        }.filter { it.text.isNotBlank() }.sortedBy { it.timeMs }.toList()
        return rows
    }

    private fun timedRunOrNull(text: String, start: String, duration: String): TimedRun? {
        val startMs = start.toLongOrNull() ?: return null
        val durMs = duration.toLongOrNull() ?: return null
        if (startMs < 0L || durMs < 0L) return null
        return TimedRun(startMs, startMs + durMs, decodeXmlEntities(text))
    }

    private fun extractLyricContent(raw: String): String {
        val match = CONTENT_ATTR.find(raw) ?: return raw
        return decodeXmlEntities(match.groupValues[1])
    }

    private fun decodeXmlEntities(value: String): String =
        EnhancedLrc.decodeEntities(value)
}
