/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-JVM confidence scorer for matching fallback metadata (Deezer, etc.) to
 * Gratia tracks, albums, and artists without false-positive artwork swaps.
 *
 * Prevents:
 * - Remix / Live / Acoustic / Instrumental / Karaoke / Sped-Up covers matching studio tracks.
 * - Different songs by a similar-named artist winning due to blind `limit=1` search.
 * - Wild duration mismatches passing off snippets or extended mixes as exact artwork.
 */
object ArtworkTrackMatcher {

    const val TRACK_MIN_CONFIDENCE = 0.72f
    const val ALBUM_MIN_CONFIDENCE = 0.74f
    const val ARTIST_MIN_CONFIDENCE = 0.80f

    enum class VersionTag {
        LIVE,
        ACOUSTIC,
        REMIX,
        INSTRUMENTAL,
        KARAOKE,
        SPED_UP,
        SLOWED,
        COVER,
        DEMO,
    }

    data class MatchScore(
        val confidence: Float,
        val accepted: Boolean,
        val reason: String,
        val isrcMatched: Boolean = false,
    )

    data class ParsedName(
        val core: String,
        val fullNormalized: String,
        val versions: Set<VersionTag>,
        val featuredArtists: Set<String>,
    )

    private val PAREN_GROUP = Regex("""\s*([(\[])([^)\]]+)[)\]]""")
    private val FEAT_TAIL = Regex("""\s+(?:feat|ft|featuring)\.?\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val DIACRITICS = Regex("""\p{InCombiningDiacriticalMarks}+""")

    private val NEUTRAL_PARENS = setOf(
        "official audio",
        "official video",
        "official music video",
        "lyric video",
        "lyrics",
        "audio",
        "explicit",
        "clean",
        "remaster",
        "remastered",
        "deluxe",
        "deluxe edition",
        "bonus track",
        "single",
        "single version",
        "album version",
        "radio edit",
    )

    fun normalizeIsrc(isrc: String?): String? {
        val cleaned = isrc?.trim()?.replace("-", "")?.uppercase(Locale.ROOT)
        return cleaned?.takeIf { it.length == 12 && it.all { ch -> ch.isLetterOrDigit() } }
    }

    fun normalizeText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val noDiacritics = DIACRITICS.replace(decomposed, "")
        return noDiacritics
            .lowercase(Locale.ROOT)
            .replace('&', ' ')
            .let { NON_ALNUM.replace(it, " ") }
            .let { MULTI_SPACE.replace(it, " ") }
            .trim()
    }

    fun parseTitle(rawTitle: String?): ParsedName {
        if (rawTitle.isNullOrBlank()) {
            return ParsedName("", "", emptySet(), emptySet())
        }
        val versions = mutableSetOf<VersionTag>()
        val featured = mutableSetOf<String>()
        var stripped = rawTitle

        // Detect version keywords and feat credits inside parenthetical/bracketed clauses
        stripped = PAREN_GROUP.replace(stripped) { match ->
            val inner = match.groupValues[2].trim()
            detectVersions(inner, versions)
            val featMatch = FEAT_TAIL.find(" $inner")
            if (featMatch != null) {
                featured += splitArtists(featMatch.groupValues[1])
            }
            val normInner = normalizeText(inner)
            val isNeutralOrVersion = NEUTRAL_PARENS.any { normInner.contains(it) } ||
                versionsFromText(inner).isNotEmpty() ||
                normInner.startsWith("feat ") || normInner.startsWith("ft ") || normInner.startsWith("featuring ")
            if (isNeutralOrVersion) "" else " $inner"
        }

        // Also detect hyphenated suffixes e.g. "Song - Live at..." or "Song - Remix"
        val dashIdx = stripped.indexOf(" - ")
        if (dashIdx > 0) {
            val tail = stripped.substring(dashIdx + 3)
            val tailVersions = versionsFromText(tail)
            if (tailVersions.isNotEmpty() || NEUTRAL_PARENS.any { normalizeText(tail).contains(it) }) {
                versions += tailVersions
                stripped = stripped.substring(0, dashIdx)
            }
        }

        // Extract inline "feat. ..." outside parens
        val featInline = FEAT_TAIL.find(stripped)
        if (featInline != null) {
            featured += splitArtists(featInline.groupValues[1])
            stripped = stripped.substring(0, featInline.range.first)
        }

        detectVersions(rawTitle, versions)
        return ParsedName(
            core = normalizeText(stripped),
            fullNormalized = normalizeText(rawTitle),
            versions = versions,
            featuredArtists = featured,
        )
    }

    fun splitArtists(rawArtist: String?): Set<String> {
        if (rawArtist.isNullOrBlank()) return emptySet()
        return rawArtist
            .split(Regex(""",|;|&|\band\b|\bx\b|\bwith\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b""", RegexOption.IGNORE_CASE))
            .map { normalizeText(it) }
            .filter { it.isNotBlank() }
            .toSet()
    }

    private fun versionsFromText(text: String): Set<VersionTag> {
        val out = mutableSetOf<VersionTag>()
        detectVersions(text, out)
        return out
    }

    private fun detectVersions(text: String, out: MutableSet<VersionTag>) {
        val norm = normalizeText(text)
        if (norm.isBlank()) return
        val tokens = norm.split(' ').toSet()
        if ("live" in tokens) out += VersionTag.LIVE
        if ("acoustic" in tokens || "unplugged" in tokens) out += VersionTag.ACOUSTIC
        if ("remix" in tokens || "rework" in tokens || "vip" in tokens) out += VersionTag.REMIX
        if ("instrumental" in tokens) out += VersionTag.INSTRUMENTAL
        if ("karaoke" in tokens) out += VersionTag.KARAOKE
        if ("sped" in tokens || "nightcore" in tokens || norm.contains("sped up")) out += VersionTag.SPED_UP
        if ("slowed" in tokens || "reverb" in tokens) out += VersionTag.SLOWED
        if ("cover" in tokens || "tribute" in tokens) out += VersionTag.COVER
        if ("demo" in tokens) out += VersionTag.DEMO
    }

    /**
     * Computes confidence in `[0f, 1f]` between a target track spec and a candidate track.
     */
    fun matchTrack(
        targetTitle: String,
        targetArtist: String,
        targetAlbum: String? = null,
        targetDurationMs: Long? = null,
        targetIsrc: String? = null,
        candidateTitle: String,
        candidateArtist: String,
        candidateAlbum: String? = null,
        candidateDurationMs: Long? = null,
        candidateIsrc: String? = null,
    ): MatchScore {
        val normTargetIsrc = normalizeIsrc(targetIsrc)
        val normCandIsrc = normalizeIsrc(candidateIsrc)
        if (normTargetIsrc != null && normTargetIsrc == normCandIsrc) {
            return MatchScore(confidence = 1.0f, accepted = true, reason = "isrc_exact", isrcMatched = true)
        }

        val parsedTarget = parseTitle(targetTitle)
        val parsedCand = parseTitle(candidateTitle)
        if (parsedTarget.core.isBlank() || parsedCand.core.isBlank()) {
            return MatchScore(0f, accepted = false, reason = "blank_title")
        }

        // Strict version safety: never mix studio art with live/remix/instrumental/cover/sped-up unless matched
        if (parsedTarget.versions != parsedCand.versions) {
            val diff = (parsedTarget.versions - parsedCand.versions) + (parsedCand.versions - parsedTarget.versions)
            if (diff.isNotEmpty()) {
                return MatchScore(0.15f, accepted = false, reason = "version_mismatch:$diff")
            }
        }

        // Duration guard when both durations are positive
        val durationAdj = if (targetDurationMs != null && targetDurationMs > 0 &&
            candidateDurationMs != null && candidateDurationMs > 0
        ) {
            val delta = abs(targetDurationMs - candidateDurationMs)
            when {
                delta > 15_000L -> return MatchScore(0.20f, accepted = false, reason = "duration_mismatch:${delta}ms")
                delta <= 2_500L -> 0.10f
                delta <= 6_000L -> 0.04f
                else -> -0.05f
            }
        } else 0f

        val titleSim = stringSimilarity(parsedTarget.core, parsedCand.core)
        if (titleSim < 0.55f) {
            return MatchScore(titleSim * 0.5f, accepted = false, reason = "title_mismatch:$titleSim")
        }

        val targetArtists = splitArtists(targetArtist) + parsedTarget.featuredArtists
        val candArtists = splitArtists(candidateArtist) + parsedCand.featuredArtists
        val artistSim = artistSetSimilarity(targetArtists, candArtists)

        // Album tie-breaker bonus if both known
        val albumAdj = if (!targetAlbum.isNullOrBlank() && !candidateAlbum.isNullOrBlank()) {
            val aSim = stringSimilarity(normalizeText(targetAlbum), normalizeText(candidateAlbum))
            when {
                aSim >= 0.85f -> 0.08f
                aSim <= 0.25f -> -0.04f
                else -> 0f
            }
        } else 0f

        val artistRequired = targetArtists.isNotEmpty() && candArtists.isNotEmpty()
        if (artistRequired && artistSim < 0.40f) {
            // Allow soundtrack compilations only if album matches tightly AND title matches nearly exactly
            if (!(albumAdj >= 0.08f && titleSim >= 0.90f)) {
                return MatchScore(0.25f, accepted = false, reason = "artist_mismatch:$artistSim")
            }
        }

        val base = (titleSim * 0.55f) + (artistSim * 0.35f) + durationAdj + albumAdj
        val score = base.coerceIn(0f, 1f)
        return MatchScore(
            confidence = score,
            accepted = score >= TRACK_MIN_CONFIDENCE,
            reason = if (score >= TRACK_MIN_CONFIDENCE) "matched" else "below_threshold:$score",
        )
    }

    fun matchAlbum(
        targetAlbum: String,
        targetArtist: String?,
        candidateAlbum: String,
        candidateArtist: String?,
    ): MatchScore {
        val tAlb = normalizeText(targetAlbum)
        val cAlb = normalizeText(candidateAlbum)
        if (tAlb.isBlank() || cAlb.isBlank()) return MatchScore(0f, false, "blank_album")
        val albumSim = stringSimilarity(tAlb, cAlb)
        if (albumSim < 0.60f) return MatchScore(albumSim * 0.5f, false, "album_mismatch")

        val tArt = splitArtists(targetArtist)
        val cArt = splitArtists(candidateArtist)
        val artistSim = if (tArt.isNotEmpty() && cArt.isNotEmpty()) artistSetSimilarity(tArt, cArt) else 0.7f
        if (tArt.isNotEmpty() && cArt.isNotEmpty() && artistSim < 0.45f) {
            return MatchScore(0.30f, false, "album_artist_mismatch")
        }
        val score = (albumSim * 0.65f + artistSim * 0.35f).coerceIn(0f, 1f)
        return MatchScore(score, score >= ALBUM_MIN_CONFIDENCE, if (score >= ALBUM_MIN_CONFIDENCE) "matched" else "below_threshold")
    }

    fun matchArtist(targetArtist: String, candidateArtist: String): MatchScore {
        val tNorm = normalizeText(targetArtist)
        val cNorm = normalizeText(candidateArtist)
        if (tNorm.isBlank() || cNorm.isBlank()) return MatchScore(0f, false, "blank_artist")
        if (tNorm == cNorm) return MatchScore(1.0f, true, "exact")
        val sim = stringSimilarity(tNorm, cNorm)
        return MatchScore(sim, sim >= ARTIST_MIN_CONFIDENCE, if (sim >= ARTIST_MIN_CONFIDENCE) "fuzzy" else "below_threshold")
    }

    private fun artistSetSimilarity(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a.any { it in b }) return 1.0f
        var best = 0f
        for (x in a) {
            for (y in b) {
                val sim = stringSimilarity(x, y)
                if (sim > best) best = sim
            }
        }
        return best
    }

    /**
     * Combined token-Jaccard + normalized edit similarity in `[0f, 1f]`.
     */
    fun stringSimilarity(a: String, b: String): Float {
        if (a == b) return if (a.isNotEmpty()) 1f else 0f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val tokensA = a.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokensB = b.split(' ').filter { it.isNotEmpty() }.toSet()
        val union = (tokensA + tokensB).size
        val jaccard = if (union == 0) 0f else (tokensA intersect tokensB).size.toFloat() / union.toFloat()
        val maxLen = maxOf(a.length, b.length)
        val editSim = 1f - (levenshtein(a, b).toFloat() / maxLen.toFloat())
        val containBonus = if ((a.length >= 4 && b.contains(a)) || (b.length >= 4 && a.contains(b))) 0.1f else 0f
        return (maxOf(jaccard, editSim) * 0.9f + containBonus).coerceIn(0f, 1f)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
