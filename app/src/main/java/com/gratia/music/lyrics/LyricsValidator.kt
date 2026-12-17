package com.gratia.music.lyrics

import com.gratia.music.data.model.LyricsEntity

/**
 * Validates and canonicalizes provider outputs and cached DB records so raw JSON,
 * HTML error pages, empty payloads, reversed timings, or broken legacy cache rows
 * are never surfaced to the listener.
 */
object LyricsValidator {

    private const val MAX_REASONABLE_TRACK_DURATION_GUARD_MS = 180_000L

    /**
     * Returns true when [text] resembles structured markup or JSON that failed to
     * parse into synced lines and must never be shown verbatim as plain lyrics.
     */
    fun looksLikeRawStructuredPayload(text: String?): Boolean {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
        ) {
            // Only flag JSON-looking strings (not `[00:12.34] ...` LRC which never ends with `]` alone across whole song,
            // or `[Verse 1]` headers that don't span `{...}` JSON objects).
            val looksLikeJsonObject = trimmed.startsWith("{")
            val looksLikeJsonArray = trimmed.startsWith("[{") || trimmed.startsWith("[\"") || trimmed == "[]"
            if (looksLikeJsonObject || looksLikeJsonArray) return true
        }
        val lower = trimmed.lowercase()
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.contains("<body") && lower.contains("<html")) {
            return true
        }
        if (trimmed.startsWith("<tt") || trimmed.startsWith("<?xml")) {
            return true
        }
        return false
    }

    /**
     * Checks parsed [LyricLine] invariants: at least one sung line, non-negative monotonic
     * timestamps, valid word boundaries (`endMs >= startMs`), and clean non-blank word text.
     */
    fun validateLines(lines: List<LyricLine>, expectedDurationMs: Long? = null): Boolean {
        val sungLines = lines.filter { !it.isGap }
        if (sungLines.isEmpty()) return false

        var prevStart = -1L
        for (line in sungLines) {
            if (line.startMs < 0L) return false
            if (line.text.isBlank()) return false
            if (line.startMs < prevStart) return false
            prevStart = line.startMs

            val lineEnd = line.endMs
            if (lineEnd != null && lineEnd < line.startMs) return false

            if (expectedDurationMs != null && expectedDurationMs > 0L) {
                // Reject obviously unit-corrupted payloads (e.g. 25,000 ms turned into 25,000,000 ms).
                if (line.startMs > expectedDurationMs + MAX_REASONABLE_TRACK_DURATION_GUARD_MS) {
                    return false
                }
            }

            var prevWordStart = -1L
            for (word in line.words) {
                if (word.text.isBlank()) return false
                if (word.startMs < 0L || word.endMs < word.startMs) return false
                if (word.startMs < prevWordStart) return false
                prevWordStart = word.startMs
                if (expectedDurationMs != null && expectedDurationMs > 0L &&
                    word.startMs > expectedDurationMs + MAX_REASONABLE_TRACK_DURATION_GUARD_MS
                ) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Validates a candidate [LyricsResult] and normalizes JSON payloads into canonical
     * Enhanced LRC / LRC text when needed. Returns null if the result is empty, malformed,
     * raw unparseable JSON, or fails timing sanity checks.
     */
    fun validateAndNormalizeResult(
        result: LyricsResult,
        expectedDurationMs: Long? = null,
        requireTimed: Boolean = true,
    ): LyricsResult? {
        if (result.text.isBlank()) return null

        val unwrappedOrRaw = if (looksLikeRawStructuredPayload(result.text)) {
            ProviderLyrics.unwrap(result.text) ?: result.text
        } else {
            result.text
        }
        val document = LyricsParser.parse(unwrappedOrRaw)
        when (document) {
            is LyricsDocument.Plain -> {
                if (requireTimed) return null
                if (looksLikeRawStructuredPayload(document.text)) return null
                if (result.syncLevel.priority >= SyncLevel.LINE.priority) return null
                if (document.text.isBlank()) return null
                return result.copy(text = document.text.trim(), timingTypeLabel = "plain")
            }
            is LyricsDocument.LineSynced -> {
                val sung = document.lines.filter { !it.isGap }
                if (ProviderLyrics.isInstrumentalLines(sung)) return null
                val hasMeaningfulTiming = sung.size == 1 || sung.any { it.startMs > 0L || it.endMs != null || it.isWordSynced }
                if (!hasMeaningfulTiming) return null
                if (!validateLines(document.lines, expectedDurationMs)) return null
                val canonicalText = when (document.format) {
                    LyricsFormat.TTML, LyricsFormat.JSON_WRAPPED_TTML -> {
                        if (document.format == LyricsFormat.JSON_WRAPPED_TTML) {
                            document.lines.filter { !it.isGap }.toLrc().ifBlank { return null }
                        } else {
                            unwrappedOrRaw
                        }
                    }
                    LyricsFormat.JSON_WORD -> document.lines.filter { !it.isGap }.toLrc().ifBlank { return null }
                    else -> {
                        if (looksLikeRawStructuredPayload(unwrappedOrRaw)) {
                            document.lines.filter { !it.isGap }.toLrc().ifBlank { return null }
                        } else {
                            unwrappedOrRaw
                        }
                    }
                }
                return result.copy(
                    text = canonicalText,
                    syncLevel = SyncLevel.LINE,
                    timingTypeLabel = "line",
                )
            }
            is LyricsDocument.WordSynced -> {
                val sung = document.lines.filter { !it.isGap }
                if (sung.none { it.isWordSynced }) return null
                if (ProviderLyrics.isInstrumentalLines(sung)) return null
                if (!validateLines(document.lines, expectedDurationMs)) return null
                val canonicalText = when (document.format) {
                    LyricsFormat.TTML -> unwrappedOrRaw
                    LyricsFormat.JSON_WRAPPED_TTML -> {
                        unwrapTtmlEnvelope(result.text)
                            ?: document.lines.filter { !it.isGap }.toEnhancedLrc().ifBlank { return null }
                    }
                    LyricsFormat.JSON_WORD -> {
                        document.lines.filter { !it.isGap }.toEnhancedLrc().ifBlank { return null }
                    }
                    LyricsFormat.ENHANCED_LRC, LyricsFormat.LRC -> {
                        if ('&' in unwrappedOrRaw) {
                            document.lines.filter { !it.isGap }.toEnhancedLrc().ifBlank { unwrappedOrRaw }
                        } else {
                            unwrappedOrRaw
                        }
                    }
                    else -> document.lines.filter { !it.isGap }.toEnhancedLrc().ifBlank { return null }
                }
                val resolvedSync = if (document.quality == LyricsQuality.SYLLABLE_SYNCED) {
                    SyncLevel.SYLLABLE
                } else {
                    SyncLevel.WORD
                }
                return result.copy(
                    text = canonicalText,
                    syncLevel = resolvedSync,
                    timingTypeLabel = if (resolvedSync == SyncLevel.SYLLABLE) "syllable" else "word",
                )
            }
        }
    }

    /**
     * Checks whether a cached automatic row should be revalidated against the
     * rebuilt ten-provider word-first chain (e.g., pre-v2 LRCLIB or line-only
     * legacy caches, while never re-downloading or downgrading valid word-synced
     * entries or manual user edits).
     */
    fun needsPipelineUpgrade(entity: LyricsEntity, expectedDurationMs: Long? = null): Boolean {
        if (entity.provider == "manual" || entity.isManuallyEdited) return false
        if (!isCachedEntryValid(entity, expectedDurationMs)) return true
        if (entity.pipelineVersion >= LyricsEntity.CURRENT_PIPELINE_VERSION) return false
        // Preserve already-verified word-synced lyrics without forcing needless re-downloads,
        // unless their provider was unreliable or unknown and missing provenance.
        if (entity.isWordLevel && !entity.sourceId.isNullOrBlank()) return false
        return true
    }

    /**
     * Checks whether an already cached Room [LyricsEntity] is safe to show or should be
     * invalidated and repaired. Manual lyrics are ALWAYS considered valid.
     */
    fun isCachedEntryValid(entity: LyricsEntity, expectedDurationMs: Long? = null): Boolean {
        if (entity.provider == "manual" || entity.isManuallyEdited) return true
        if (entity.text.isBlank()) return false

        // Reject cached rows produced by the removed broken Lyrically NetEase provider
        if (entity.providerName.equals("Lyrically", ignoreCase = true)) {
            return false
        }

        val document = LyricsParser.parse(entity.text)
        return when (document) {
            is LyricsDocument.Plain -> !looksLikeRawStructuredPayload(document.text)
            is LyricsDocument.LineSynced -> validateLines(document.lines, expectedDurationMs)
            is LyricsDocument.WordSynced -> validateLines(document.lines, expectedDurationMs)
        }
    }

    private fun unwrapTtmlEnvelope(raw: String): String? {
        val unwrapped = ProviderLyrics.unwrap(raw)?.trim().orEmpty()
        return if (unwrapped.startsWith("<") && TtmlLyrics.parse(unwrapped).isNotEmpty()) unwrapped else null
    }
}
