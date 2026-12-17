package com.gratia.music.data.metadata

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.gratia.music.data.model.SongEntity
import java.util.Locale

/**
 * Extracts, parses, and normalizes audio genre metadata across local scans,
 * Room repositories, Library -> Genres, Search, and Listening Stats.
 *
 * Handles:
 * - Multi-genre strings (`"Indie; Alternative Rock"`, `"Pop / Electronic"`, `"Jazz, Soul"`).
 * - Whitespace/punctuation cleanup and case-insensitive canonicalization (`"rock"` == `"Rock"`).
 * - ID3v1 numeric genre tags (`"(17)"` or `"17"` -> `"Rock"`).
 * - Filtering meaningless placeholder values (`"<unknown>"`, `"unknown"`, `"none"`, `"other"`).
 */
object GenreNormalizer {

    private val DELIMITERS = Regex("""[;,|\u0000]+|\s*/\s*""")
    private val ID3V1_WRAPPED = Regex("""^\((\d{1,3})\)(?:\s*(.+))?$""")
    private val IGNORED_TOKENS = setOf(
        "", "<unknown>", "unknown", "none", "null", "n/a", "na", "other", "misc", "genre", "-",
    )

    private val KNOWN_CANONICAL_CASING = mapOf(
        "r&b" to "R&B",
        "rnb" to "R&B",
        "edm" to "EDM",
        "idm" to "IDM",
        "hip-hop" to "Hip-Hop",
        "hip hop" to "Hip-Hop",
        "lo-fi" to "Lo-Fi",
        "lofi" to "Lo-Fi",
        "k-pop" to "K-Pop",
        "j-pop" to "J-Pop",
        "j-rock" to "J-Rock",
        "k-rock" to "K-Rock",
        "alt-rock" to "Alt-Rock",
        "synth-pop" to "Synth-Pop",
        "synthwave" to "Synthwave",
        "ost" to "OST",
        "dnb" to "Drum & Bass",
        "drum & bass" to "Drum & Bass",
        "drum and bass" to "Drum & Bass",
        "uk garage" to "UK Garage",
        "uk drill" to "UK Drill",
    )

    // Standard ID3v1 genre table (indices 0..79 core + key modern extensions up to 147).
    private val ID3V1_GENRES = mapOf(
        0 to "Blues", 1 to "Classic Rock", 2 to "Country", 3 to "Dance", 4 to "Disco",
        5 to "Funk", 6 to "Grunge", 7 to "Hip-Hop", 8 to "Jazz", 9 to "Metal",
        10 to "New Age", 11 to "Oldies", 12 to "Other", 13 to "Pop", 14 to "R&B",
        15 to "Rap", 16 to "Reggae", 17 to "Rock", 18 to "Techno", 19 to "Industrial",
        20 to "Alternative", 21 to "Ska", 22 to "Death Metal", 24 to "Soundtrack",
        25 to "Euro-Techno", 26 to "Ambient", 27 to "Trip-Hop", 28 to "Vocal",
        31 to "Trance", 32 to "Classical", 33 to "Instrumental", 34 to "Acid",
        35 to "House", 36 to "Game", 37 to "Sound Clip", 38 to "Gospel", 40 to "Alt-Rock",
        41 to "Bass", 42 to "Soul", 43 to "Punk", 52 to "Electronic", 53 to "Pop-Folk",
        54 to "Eurodance", 57 to "Comedy", 62 to "Pop/Funk", 66 to "New Wave",
        67 to "Psychedelic", 68 to "Rave", 69 to "Showtunes", 79 to "Hard Rock",
        80 to "Folk", 81 to "Folk-Rock", 84 to "Fast Fusion", 88 to "Celtic",
        89 to "Bluegrass", 90 to "Avantgarde", 91 to "Gothic Rock", 92 to "Progressive Rock",
        93 to "Psychedelic Rock", 94 to "Symphonic Rock", 95 to "Slow Rock",
        98 to "Acoustic", 121 to "Punk Rock", 128 to "Club-House", 131 to "Indie",
        132 to "BritPop", 137 to "Heavy Metal", 141 to "Christian Rock", 144 to "Thrash Metal",
        145 to "Anime", 146 to "J-Pop", 147 to "Synthpop",
    )

    /**
     * Parses a raw genre string into canonical, deduplicated genre display labels.
     */
    fun parseGenres(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val cleanedRaw = raw.trim()

        // Handle bare "(17)" or "(13)Pop" ID3v1 tags before delimiter splitting.
        val id3Match = ID3V1_WRAPPED.matchEntire(cleanedRaw)
        if (id3Match != null) {
            val code = id3Match.groupValues[1].toIntOrNull()
            val suffix = id3Match.groupValues[2].trim()
            val resolved = when {
                suffix.isNotEmpty() -> parseGenres(suffix)
                code != null -> listOfNotNull(ID3V1_GENRES[code]).filter { it.lowercase(Locale.ROOT) !in IGNORED_TOKENS }
                else -> emptyList()
            }
            if (resolved.isNotEmpty()) return resolved
        }

        val byKey = LinkedHashMap<String, String>()
        val rawTokens = DELIMITERS.split(cleanedRaw)
        for (token in rawTokens) {
            val trimmed = token.trim().replace(Regex("""\s+"""), " ")
            if (trimmed.isBlank()) continue

            // Bare numeric ID3 code e.g. "17"
            val numericId3 = trimmed.toIntOrNull()?.let { ID3V1_GENRES[it] }
            val candidate = (numericId3 ?: trimmed).trim()
            val lower = candidate.lowercase(Locale.ROOT)
            if (lower in IGNORED_TOKENS) continue
            // Reject purely numeric strings that didn't map to an ID3 genre
            if (candidate.all { it.isDigit() }) continue

            val canonical = canonicalDisplay(candidate)
            val canonicalKey = canonical.lowercase(Locale.ROOT)
            byKey.putIfAbsent(canonicalKey, canonical)
        }
        return byKey.values.toList()
    }

    /**
     * Produces a clean canonical string for persisting into `SongEntity.genre` (or null if empty).
     */
    fun normalizeStoredTag(raw: String?): String? {
        val parsed = parseGenres(raw)
        return if (parsed.isEmpty()) null else parsed.joinToString("; ")
    }

    /**
     * Groups tracks into unique normalized genres sorted by track count descending, then alphabetically.
     */
    fun groupSongsByGenre(songs: List<SongEntity>): List<Pair<String, List<SongEntity>>> {
        val displayNames = LinkedHashMap<String, String>()
        val buckets = LinkedHashMap<String, MutableList<SongEntity>>()

        songs.forEach { song ->
            val genres = parseGenres(song.genre)
            genres.forEach { display ->
                val key = display.lowercase(Locale.ROOT)
                displayNames.putIfAbsent(key, display)
                val list = buckets.getOrPut(key) { mutableListOf() }
                if (list.none { it.id == song.id }) {
                    list.add(song)
                }
            }
        }

        return buckets.entries
            .map { (key, trackList) ->
                (displayNames[key] ?: key) to trackList.sortedBy { it.title.lowercase(Locale.ROOT) }
            }
            .sortedWith(
                compareByDescending<Pair<String, List<SongEntity>>> { it.second.size }
                    .thenBy { it.first.lowercase(Locale.ROOT) }
            )
    }

    /** Returns every track matching [genreName] (normalized, supporting multi-genre tags). */
    fun songsMatchingGenre(songs: List<SongEntity>, genreName: String): List<SongEntity> {
        val targetKeys = parseGenres(genreName).map { it.lowercase(Locale.ROOT) }.toSet()
        if (targetKeys.isEmpty()) return emptyList()
        return songs.filter { song ->
            parseGenres(song.genre).any { g -> g.lowercase(Locale.ROOT) in targetKeys }
        }.sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    /** Best-effort embedded genre extraction using Android's [MediaMetadataRetriever]. */
    fun extractGenreFromAudio(context: Context, uri: Uri?, filePath: String?): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            var configured = false
            if (uri != null) {
                configured = runCatching {
                    retriever.setDataSource(context, uri)
                    true
                }.getOrDefault(false)
            }
            if (!configured && !filePath.isNullOrBlank()) {
                configured = runCatching {
                    retriever.setDataSource(filePath)
                    true
                }.getOrDefault(false)
            }
            if (!configured) return null
            normalizeStoredTag(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE))
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun canonicalDisplay(value: String): String {
        val lower = value.lowercase(Locale.ROOT)
        KNOWN_CANONICAL_CASING[lower]?.let { return it }

        return value.split(' ').joinToString(" ") { word ->
            val wordLower = word.lowercase(Locale.ROOT)
            KNOWN_CANONICAL_CASING[wordLower] ?: word.split('-').joinToString("-") { seg ->
                if (seg.isEmpty()) seg
                else seg.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
            }
        }
    }
}
