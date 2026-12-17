package com.gratia.music.lyrics

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

/**
 * Parser for JSON-structured word- and syllable-level lyrics (LyricsPlus v2,
 * Lyrically/NetEase word arrays, and fractional-second word JSON formats).
 *
 * Uses explicit field-unit semantics instead of magnitude heuristics (`< 100000`)
 * so millisecond values such as `25_000` remain `25_000L` ms rather than being
 * multiplied into `25_000_000L` ms. Merges split syllables via [SyllableRuns]
 * while preserving explicit word boundaries and non-negative timings.
 */
object JsonWordLyricsParser {

    /** Keys defined strictly in milliseconds by their wire schemas (LyricsPlus v2, Lyrically/LrcUtils). */
    private val MS_KEYS = setOf(
        "startMs",
        "start_ms",
        "endMs",
        "end_ms",
        "timestamp",
        "endtime",
        "time",
        "duration",
        "startTimeMs",
        "endTimeMs",
    )

    /** Keys defined strictly in fractional/whole seconds. */
    private val SECOND_KEYS = setOf(
        "start_time",
        "end_time",
        "start",
        "end",
        "startSec",
        "start_sec",
        "endSec",
        "end_sec",
    )

    fun parse(jsonString: String): List<LyricLine> {
        val trimmed = jsonString.trim()
        if (trimmed.isEmpty()) return emptyList()

        val rootUnitIsSeconds = resolveUnitOverride(trimmed)

        val array: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                // Only treat arrays containing actual line payloads; reject status/error envelopes.
                obj.optJSONArray("lyrics")
                    ?: obj.optJSONArray("lines")
                    ?: return emptyList()
            }
            else -> return emptyList()
        }

        if (array.length() == 0) return emptyList()

        val rawLines = ArrayList<LyricLine>(array.length())
        for (i in 0 until array.length()) {
            val lineObj = array.optJSONObject(i) ?: return emptyList()
            val explicitLineUnitSeconds = resolveObjectUnitOverride(lineObj) ?: rootUnitIsSeconds

            val lineStartMs = parseTimestampMs(
                lineObj,
                explicitLineUnitSeconds,
                "startMs",
                "start_ms",
                "timestamp",
                "time",
                "start_time",
                "start",
                "startSec",
                "start_sec",
            ) ?: return emptyList()

            if (lineStartMs < 0L) return emptyList()

            val directEndMs = parseTimestampMs(
                lineObj,
                explicitLineUnitSeconds,
                "endMs",
                "end_ms",
                "endtime",
                "end_time",
                "end",
                "endSec",
                "end_sec",
            )
            val durationMs = parseTimestampMs(lineObj, explicitLineUnitSeconds, "duration")
            val lineEndMs = when {
                directEndMs != null -> directEndMs
                durationMs != null -> {
                    if (durationMs < 0L) return emptyList()
                    lineStartMs + durationMs
                }
                else -> null
            }

            if (lineEndMs != null && lineEndMs < lineStartMs) {
                return emptyList()
            }

            val runsArray = lineObj.optJSONArray("syllabus")
                ?: lineObj.optJSONArray("syllables")
                ?: lineObj.optJSONArray("words")
                ?: lineObj.optJSONArray("text")

            val runs = if (runsArray != null && runsArray.length() > 0) {
                extractTimedRuns(runsArray, explicitLineUnitSeconds) ?: return emptyList()
            } else {
                emptyList()
            }

            val words = if (runs.isNotEmpty()) {
                val isSyllableArray = lineObj.has("syllabus") || lineObj.has("syllables")
                SyllableRuns.wordsFromRuns(runs, spacingIsExplicit = isSyllableArray)
            } else {
                emptyList()
            }

            val explicitText = extractPlainLineText(lineObj)
            val lineText = when {
                explicitText.isNotEmpty() -> explicitText
                words.isNotEmpty() -> words.joinToString(" ") { it.text }
                else -> ""
            }

            if (lineText.isEmpty() && words.isEmpty()) {
                continue
            }

            val normalizedStartMs = if (words.isNotEmpty()) minOf(lineStartMs, words.first().startMs) else lineStartMs
            val normalizedEndMs = when {
                lineEndMs != null -> lineEndMs
                words.isNotEmpty() -> words.last().endMs
                else -> null
            }

            val translation = lineObj.optString("translation", "").trim().takeIf { it.isNotEmpty() }
            val romanization = lineObj.optString("romanization", "").trim().takeIf { it.isNotEmpty() }

            rawLines += LyricLine(
                startMs = normalizedStartMs,
                text = lineText,
                words = words,
                endMs = normalizedEndMs,
                translation = translation,
                romanization = romanization,
            )
        }

        if (rawLines.isEmpty()) return emptyList()
        return rawLines.sortedBy { it.startMs }
    }

    private fun extractTimedRuns(array: JSONArray, unitOverrideSeconds: Boolean?): List<TimedRun>? {
        val runs = ArrayList<TimedRun>(array.length())
        for (j in 0 until array.length()) {
            val wObj = array.optJSONObject(j) ?: return null
            val rawWordText = when {
                wObj.has("word") && !wObj.isNull("word") -> wObj.optString("word", "")
                wObj.has("text") && !wObj.isNull("text") -> wObj.optString("text", "")
                else -> ""
            }
            if (rawWordText.isEmpty()) continue
            if (rawWordText.isBlank()) {
                val sepTime = parseTimestampMs(
                    wObj,
                    resolveObjectUnitOverride(wObj) ?: unitOverrideSeconds,
                    "startMs", "start_ms", "timestamp", "time", "start_time", "start", "startSec", "start_sec",
                ) ?: 0L
                runs += TimedRun(startMs = sepTime, endMs = sepTime, raw = rawWordText)
                continue
            }

            val wUnit = resolveObjectUnitOverride(wObj) ?: unitOverrideSeconds
            val wStart = parseTimestampMs(
                wObj,
                wUnit,
                "startMs",
                "start_ms",
                "timestamp",
                "time",
                "start_time",
                "start",
                "startSec",
                "start_sec",
            ) ?: return null

            if (wStart < 0L) return null

            val directEnd = parseTimestampMs(
                wObj,
                wUnit,
                "endMs",
                "end_ms",
                "endtime",
                "end_time",
                "end",
                "endSec",
                "end_sec",
            )
            val dur = parseTimestampMs(wObj, wUnit, "duration")
            val wEnd = when {
                directEnd != null -> directEnd
                dur != null -> {
                    if (dur < 0L) return null
                    wStart + dur
                }
                else -> wStart
            }
            if (wEnd < wStart) return null

            val isPart = if (wObj.has("part") && !wObj.isNull("part")) wObj.optBoolean("part") else null
            runs += TimedRun(
                startMs = wStart,
                endMs = wEnd,
                raw = rawWordText,
                isPart = isPart,
            )
        }
        return runs
    }

    private fun extractPlainLineText(lineObj: JSONObject): String {
        val textVal = lineObj.opt("text")
        if (textVal is String) return textVal.trim()
        val lineVal = lineObj.optString("line", "").trim()
        if (lineVal.isNotEmpty()) return lineVal
        return lineObj.optString("words", "").takeIf { !lineObj.has("words") || lineObj.opt("words") is String }?.trim().orEmpty()
    }

    private fun parseTimestampMs(
        obj: JSONObject,
        unitOverrideSeconds: Boolean?,
        vararg candidateKeys: String,
    ): Long? {
        for (key in candidateKeys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            if (value !is Number) continue
            val d = value.toDouble()
            if (!d.isFinite() || d < 0.0) return null

            val useSeconds = when {
                key in MS_KEYS -> false
                unitOverrideSeconds != null -> unitOverrideSeconds
                key in SECOND_KEYS -> true
                else -> false
            }
            return if (useSeconds) (d * 1000.0).roundToLong() else d.toLong()
        }
        return null
    }

    private fun resolveUnitOverride(trimmedJson: String): Boolean? {
        if (!trimmedJson.startsWith("{")) return null
        return runCatching { resolveObjectUnitOverride(JSONObject(trimmedJson)) }.getOrNull()
    }

    private fun resolveObjectUnitOverride(obj: JSONObject): Boolean? {
        val rawUnit = obj.optString("unit", "").ifBlank { obj.optString("timeUnit", "") }.trim().lowercase()
        return when (rawUnit) {
            "s", "sec", "second", "seconds" -> true
            "ms", "millisecond", "milliseconds" -> false
            else -> null
        }
    }
}
