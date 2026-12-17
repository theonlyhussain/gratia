package com.gratia.music.utils

import com.gratia.music.data.model.SongEntity
import org.json.JSONArray
import java.text.Normalizer
import java.util.Locale

/**
 * Conservative, metadata-aware artist credit parser.
 *
 * Design rules:
 * 1. Prefer structured artist metadata ([SongEntity.artistNamesJson] / `List<String>`)
 *    whenever available rather than splitting a flattened display credit string.
 * 2. When only a raw display string is available, never split on ambiguous tokens or
 *    characters (`and`, `&`, commas, semicolons, slashes, `+`) — names such as
 *    `She and Him`, `Simon & Garfunkel`, `Earth, Wind & Fire`, `Tyler, The Creator`,
 *    and `Florence + The Machine` remain intact with zero hardcoded exception lists.
 * 3. Split raw credits only on explicit featuring collaboration markers
 *    (`feat.`, `ft.`, `featuring`), including bracketed/parenthesized forms.
 */
object ArtistParser {

    private val MULTI_WHITESPACE = Regex("""\s+""")
    private val COMBINING_MARKS = Regex("""\p{Mn}+""")

    // Bracketed featuring clause anywhere inside the raw artist string:
    // e.g. "Artist A (feat. Artist B)" or "Artist A [ft. Artist B]"
    private val BRACKETED_FEATURING = Regex(
        """[(\[]\s*(?:feat\.?|ft\.?|featuring)\s+([^)\]]+?)\s*[)\]]""",
        RegexOption.IGNORE_CASE,
    )

    // Inline featuring separator with non-whitespace content on both sides so leading tokens
    // such as "Ft. Worth" are never treated as a collaboration split.
    private val INLINE_FEATURING = Regex(
        """(?<=\S)\s+(?:feat\.|feat\b|ft\.|ft\b|featuring\b)\s+(?=\S)""",
        RegexOption.IGNORE_CASE,
    )

    fun parseArtists(song: SongEntity?): List<String> {
        if (song == null) return emptyList()
        val structured = decodeStructuredArtists(song.artistNamesJson)
        return parseArtists(structuredArtists = structured, rawArtistString = song.artist)
    }

    fun parseArtists(
        structuredArtists: List<String>?,
        rawArtistString: String?,
    ): List<String> {
        if (!structuredArtists.isNullOrEmpty()) {
            val normalizedStructured = cleanAndDeduplicate(structuredArtists)
            if (normalizedStructured.isNotEmpty()) {
                return normalizedStructured
            }
        }
        return parseArtists(rawArtistString)
    }

    fun parseArtists(rawArtistString: String?): List<String> {
        val raw = normalizeWhitespace(rawArtistString)
        if (isUnknownOrBlank(raw)) return emptyList()

        val collected = mutableListOf<String>()

        // 1. Extract any parenthesized/bracketed featuring clauses first.
        val featuredFromBrackets = mutableListOf<String>()
        val withoutBrackets = BRACKETED_FEATURING.replace(raw) { match ->
            val guest = match.groupValues[1]
            featuredFromBrackets += splitExplicitFeaturingOnly(guest)
            " "
        }.let(::normalizeWhitespace)

        // 2. Split remaining main segment strictly on unambiguous inline featuring markers.
        if (withoutBrackets.isNotEmpty()) {
            collected += splitExplicitFeaturingOnly(withoutBrackets)
        }
        collected += featuredFromBrackets

        return cleanAndDeduplicate(collected)
    }

    private fun splitExplicitFeaturingOnly(text: String): List<String> {
        val clean = normalizeWhitespace(text)
        if (clean.isEmpty()) return emptyList()
        return INLINE_FEATURING.split(clean)
            .map(::normalizeWhitespace)
            .filter { it.isNotEmpty() }
    }

    private fun cleanAndDeduplicate(entries: List<String>): List<String> {
        val seenKeys = LinkedHashSet<String>()
        val out = ArrayList<String>(entries.size)
        for (entry in entries) {
            val cleaned = normalizeWhitespace(entry)
            if (isUnknownOrBlank(cleaned)) continue
            val key = normalizeIdentity(cleaned)
            if (key.isEmpty()) continue
            if (seenKeys.add(key)) {
                out += cleaned
            }
        }
        return out
    }

    fun getPrimaryArtist(song: SongEntity): String =
        parseArtists(song).firstOrNull()
            ?: normalizeWhitespace(song.artist).takeUnless(::isUnknownArtistName).orEmpty()

    fun getPrimaryArtist(
        rawArtistString: String?,
        structuredArtists: List<String>? = null,
    ): String =
        parseArtists(structuredArtists, rawArtistString).firstOrNull()
            ?: normalizeWhitespace(rawArtistString).takeUnless(::isUnknownArtistName).orEmpty()

    fun artistsMatch(song: SongEntity, targetArtistName: String): Boolean {
        val targetKey = normalizeIdentity(targetArtistName)
        if (targetKey.isEmpty()) return false
        return parseArtists(song).any { normalizeIdentity(it) == targetKey }
    }

    fun artistsMatch(
        rawArtistString: String?,
        targetArtistName: String,
        structuredArtists: List<String>? = null,
    ): Boolean {
        val targetKey = normalizeIdentity(targetArtistName)
        if (targetKey.isEmpty()) return false
        return parseArtists(structuredArtists, rawArtistString).any {
            normalizeIdentity(it) == targetKey
        }
    }

    fun resolveArtistId(song: SongEntity, selectedArtistName: String): String? {
        val targetKey = normalizeIdentity(selectedArtistName)
        if (targetKey.isEmpty()) return null
        val names = decodeStructuredArtists(song.artistNamesJson)
        val ids = decodeStructuredIds(song.providerArtistIdsJson)
        if (names.isNotEmpty()) {
            val matchedIndex = names.indexOfFirst { normalizeIdentity(it) == targetKey }
            if (matchedIndex >= 0) {
                val mappedId = ids.getOrNull(matchedIndex)?.takeIf { it.isNotBlank() }
                if (mappedId != null) return mappedId
            }
        }
        val parsed = parseArtists(song)
        return song.providerArtistId?.takeIf {
            it.isNotBlank() && parsed.firstOrNull()?.let(::normalizeIdentity) == targetKey
        }
    }

    fun normalizeIdentity(name: String?): String {
        val collapsed = normalizeWhitespace(name)
        if (collapsed.isEmpty()) return ""
        return Normalizer.normalize(collapsed, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
    }

    fun encodeStructuredArtists(artists: List<String>?): String? {
        if (artists.isNullOrEmpty()) return null
        val cleaned = artists.map(::normalizeWhitespace).filter { !isUnknownOrBlank(it) }
        if (cleaned.isEmpty()) return null
        return JSONArray(cleaned).toString()
    }

    fun decodeStructuredArtists(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            List(array.length()) { index -> array.optString(index, "") }
                .map(::normalizeWhitespace)
                .filter { !isUnknownOrBlank(it) }
        }.getOrDefault(emptyList())
    }

    fun encodeStructuredIds(ids: List<String?>?): String? {
        if (ids.isNullOrEmpty() || ids.all { it.isNullOrBlank() }) return null
        return JSONArray(ids.map { it?.trim().orEmpty() }).toString()
    }

    fun decodeStructuredIds(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            List(array.length()) { index -> array.optString(index, "").trim() }
        }.getOrDefault(emptyList())
    }

    private fun normalizeWhitespace(value: String?): String =
        value?.replace(MULTI_WHITESPACE, " ")?.trim().orEmpty()

    fun isUnknownArtistName(value: String?): Boolean {
        val trimmed = value?.let(::normalizeWhitespace).orEmpty()
        return isUnknownOrBlank(trimmed)
    }

    private fun isUnknownOrBlank(value: String): Boolean =
        value.isBlank() ||
            value.equals("unknown", ignoreCase = true) ||
            value.equals("<unknown>", ignoreCase = true) ||
            value.equals("unknown artist", ignoreCase = true) ||
            value.equals("<unknown artist>", ignoreCase = true) ||
            value.equals("n/a", ignoreCase = true) ||
            value.equals("none", ignoreCase = true) ||
            value.equals("null", ignoreCase = true)
}
