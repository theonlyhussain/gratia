package com.gratia.music.lyrics

import com.gratia.music.utils.ArtistParser
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Shared recording validation and query normalization for lyrics providers.
 *
 * Ensures that an API hit is only accepted when the title, recording version
 * (live, acoustic, remix, remastered edition, sped-up, slowed, etc.), artist,
 * and duration match the playing track — instead of blindly picking index 0 of
 * search results.
 */
object LyricsMatching {

    private val PACKAGING_BRACKETED = Regex(
        """\s*[(\[](?:official(?:\s+music)?\s*(?:video|audio|lyric(?:s)?(?:\s+video)?|visualizer)?|""" +
            """lyric(?:s)?\s*video|visualizer|audio|video|hd|hq|4k|explicit|clean|""" +
            """from\s+["'“”]?[^)\]]*["'“”]?)[)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_PIPE_NOISE = Regex(
        """\s*\|\s*(?:official|lyric|audio|music|full).*$""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_TOPIC = Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE)
    private val BRACKETED = Regex("""[(\[]([^)\]]*)[)\]]""")
    private val COMBINING_MARKS = Regex("""\p{Mn}+""")
    private val WHITESPACE = Regex("""\s+""")

    /**
     * Explicit collaboration tokens used strictly inside recording matcher artist
     * comparisons after structured credits are consulted; never exposed as
     * UI artist splits.
     */
    private val MATCHER_CREDITS_SPLIT = Regex(
        """\s*(?:feat\.?|ft\.?|featuring|\bvs\.?\b)\s*""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Keywords identifying a distinct recording edition or cut. If one side
     * specifies a cut marker and the other does not (or specifies a conflicting
     * marker), they must not match.
     */
    private val VERSION_WORDS = setOf(
        "live",
        "remix",
        "remixed",
        "mix",
        "acoustic",
        "unplugged",
        "instrumental",
        "karaoke",
        "cappella",
        "acapella",
        "demo",
        "edit",
        "version",
        "cover",
        "sped",
        "slowed",
        "reverb",
        "nightcore",
        "lofi",
        "orchestral",
        "extended",
        "remaster",
        "remastered",
    )

    /** Generic album-label descriptors inside parens that don't mark a separate cut. */
    private val EDITION_FLUFF = setOf("album version", "original version", "original mix")

    /**
     * Cleans packaging noise from a song title while preserving meaningful
     * recording identifiers such as Live, Acoustic, Remix, Remastered edition,
     * Sped-Up, and Slowed.
     */
    fun forLyricsSearch(title: String): String =
        title.replace(PACKAGING_BRACKETED, " ")
            .replace(TRAILING_PIPE_NOISE, "")
            .replace(WHITESPACE, " ")
            .trim()
            .ifEmpty { title.trim() }

    /**
     * Cleans topic suffixes and extracts the primary artist credit without
     * splitting legitimate names such as "She and Him" or "Simon & Garfunkel".
     */
    fun artistForLyricsSearch(rawArtist: String, structuredArtists: List<String> = emptyList()): String {
        val cleaned = rawArtist.replace(TRAILING_TOPIC, "").trim()
        val parsed = ArtistParser.parseArtists(structuredArtists, cleaned)
        return parsed.firstOrNull()?.replace(TRAILING_TOPIC, "")?.trim() ?: cleaned
    }

    /** Core title stripped of bracketed tags, dash suffixes, and featuring tails for equality matching. */
    fun coreTitle(title: String): String {
        var working = forLyricsSearch(title)
            .replace(BRACKETED, " ")
            .substringBefore(" - ")
        working = working.replace(MATCHER_CREDITS_SPLIT, " ")
        return normalized(working).ifEmpty { normalized(title) }
    }

    /** Version tokens found in brackets or after ` - ` or explicit trailing words. */
    fun versionTags(title: String): Set<String> {
        val bracketParts = BRACKETED.findAll(title)
            .map { it.groupValues[1].trim() }
            .filter { it.lowercase(Locale.ROOT) !in EDITION_FLUFF }
            .joinToString(" ")
        val dashTail = title.substringAfter(" - ", "")
        val rawTokens = normalized("$bracketParts $dashTail")
            .split(' ')
            .filter { it in VERSION_WORDS }
            .toMutableSet()

        // Also detect unbracketed explicit version tokens like "Song Sped Up" / "Song Slowed"
        val normalizedFull = normalized(title).split(' ')
        for (token in normalizedFull) {
            if (token in setOf("remix", "live", "acoustic", "instrumental", "karaoke", "nightcore")) {
                rawTokens += token
            }
        }
        return rawTokens
    }

    fun versionsMatch(expectedTitle: String, candidateTitle: String): Boolean {
        val wanted = versionTags(expectedTitle)
        val candidate = versionTags(candidateTitle)
        if (wanted == candidate) return true

        // Allow studio remaster equivalence ONLY when the remaining version tags match
        // (e.g., "Bohemian Rhapsody" vs "Bohemian Rhapsody (2011 Remaster)"),
        // EXCEPT when one side explicitly says "remastered" while the other is a live/remix/etc.,
        // OR if neither side has remaster mismatching an explicit remastered requirement when non-remastered conflicts.
        val remasterKeys = setOf("remaster", "remastered")
        val wantedNonRemaster = wanted - remasterKeys
        val candNonRemaster = candidate - remasterKeys
        if (wantedNonRemaster != candNonRemaster) return false
        if (wanted.any { it in remasterKeys } && candidate.none { it in remasterKeys }) {
            // Query explicitly requested a remastered edition while candidate isn't marked remastered
            return false
        }
        return true
    }

    /**
     * Checks whether candidate and target share at least one normalized artist entity.
     * Avoids naive substring `.contains()` collisions such as matching "Queen" against "Queensrÿche".
     */
    fun artistsOverlap(
        expectedArtist: String,
        candidateArtist: String?,
        structuredExpected: List<String> = emptyList(),
    ): Boolean {
        val expectedList = artistTokensList(expectedArtist, structuredExpected)
        if (expectedList.isEmpty()) return true
        val candidateRaw = candidateArtist?.trim().orEmpty()
        if (candidateRaw.isEmpty()) return false
        val candidateList = artistTokensList(candidateRaw, emptyList())
        if (candidateList.isEmpty()) return false

        return expectedList.any { exp ->
            candidateList.any { cand -> exp == cand }
        }
    }

    private fun artistTokensList(rawArtist: String, structured: List<String>): Set<String> {
        val clean = rawArtist.replace(TRAILING_TOPIC, "").trim()
        val entities = ArtistParser.parseArtists(structured, clean)
        val out = linkedSetOf<String>()
        // Always include the full normalized credit phrase (e.g. "she and him", "earth wind fire")
        val fullNorm = normalized(clean)
        if (fullNorm.isNotEmpty()) out += fullNorm
        for (entity in entities) {
            val norm = normalized(entity)
            if (norm.isNotEmpty()) out += norm
            // When comparing multi-artist catalog credits during matching (e.g. "Daft Punk, Pharrell Williams"),
            // include separated sub-credits without enabling false partial word hits ("Queen" != "Queensryche").
            entity.split(Regex("""\s*(?:,|&|;|/|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b)\s*""", RegexOption.IGNORE_CASE))
                .map { normalized(it) }
                .filter { it.isNotEmpty() }
                .forEach { out += it }
        }
        return out
    }

    /**
     * Evaluates a search candidate against expected track metadata.
     * Returns null when rejected; returns a score >= 0 and durationDifferenceMs when accepted.
     */
    data class MatchVerdict(
        val confidence: Int,
        val durationDifferenceMs: Long,
    )

    fun evaluateMatch(
        expectedTitle: String,
        expectedArtist: String,
        expectedAlbum: String?,
        expectedDurationMs: Long?,
        candidateTitle: String?,
        candidateArtist: String?,
        candidateAlbum: String? = null,
        candidateDurationMs: Long? = null,
        maxDurationToleranceMs: Long = 10_000L,
        allowUnstatedDuration: Boolean = true,
    ): MatchVerdict? {
        val candTitle = candidateTitle?.takeIf { it.isNotBlank() } ?: return null
        val coreExpected = coreTitle(expectedTitle)
        val coreCand = coreTitle(candTitle)
        if (coreExpected.isEmpty() || coreCand.isEmpty()) return null
        if (coreExpected != coreCand) return null

        if (!versionsMatch(expectedTitle, candTitle)) return null

        if (!artistsOverlap(expectedArtist, candidateArtist)) return null

        val durationDiffMs = if (expectedDurationMs != null && expectedDurationMs > 0L && candidateDurationMs != null && candidateDurationMs > 0L) {
            val diff = abs(expectedDurationMs - candidateDurationMs)
            if (diff > maxDurationToleranceMs) return null
            diff
        } else if (!allowUnstatedDuration && expectedDurationMs != null && expectedDurationMs > 0L) {
            return null
        } else {
            0L
        }

        var confidence = 85
        if (!expectedAlbum.isNullOrBlank() && !candidateAlbum.isNullOrBlank()) {
            if (normalized(expectedAlbum) == normalized(candidateAlbum)) {
                confidence += 10
            }
        }
        if (durationDiffMs <= 2_000L && candidateDurationMs != null && candidateDurationMs > 0L) {
            confidence += 5
        }
        return MatchVerdict(
            confidence = confidence.coerceIn(0, 100),
            durationDifferenceMs = durationDiffMs,
        )
    }

    fun normalized(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .replace(WHITESPACE, " ")
            .trim()
}
