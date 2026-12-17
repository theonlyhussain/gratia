package com.gratia.music.lyrics

/**
 * The ten lyrics providers supported by Gratia, declared in exact default priority.
 *
 * Word- and syllable-timed sources lead the chain; [LyricsRepository] selects the
 * highest-priority valid word/syllable-synced match across the chain, keeping the
 * highest-priority valid line-synced match only as a fallback when no provider
 * supplies usable word timings.
 */
enum class LyricsSource(
    val id: String,
    val label: String,
    val detail: String,
    /** Whether this provider is capable of returning word or syllable timings. */
    val wordSynced: Boolean,
) {
    LRC_RED(
        id = "lrc_red",
        label = "lrc.red",
        detail = "Apple Music TTML by ISRC or validated recording search",
        wordSynced = true,
    ),
    BINI_LYRICS(
        id = "binilyrics",
        label = "BiniLyrics",
        detail = "TTML matched by recording ISRC or metadata",
        wordSynced = true,
    ),
    BETTER_LYRICS(
        id = "betterlyrics",
        label = "BetterLyrics",
        detail = "Word and syllable TTML timings via BetterLyrics",
        wordSynced = true,
    ),
    BETTER_LYRICS_PORTATO(
        id = "betterlyrics_portato",
        label = "BetterLyrics Portato",
        detail = "QQ Music karaoke timings via BetterLyrics Portato",
        wordSynced = true,
    ),
    LYRICS_PLUS(
        id = "lyricsplus",
        label = "LyricsPlus",
        detail = "Syllable-by-syllable JSON across community mirrors",
        wordSynced = true,
    ),
    UNISON(
        id = "unison",
        label = "Unison",
        detail = "Community TTML and LRC contributions",
        wordSynced = true,
    ),
    YOUTUBE_CAPTIONS(
        id = "youtube_captions",
        label = "YouTube captions",
        detail = "Timed caption cues for the exact playing video",
        wordSynced = false,
    ),
    YOUTUBE_MUSIC(
        id = "youtube_music",
        label = "YouTube Music",
        detail = "Timed lyrics from the playing track's Lyrics tab",
        wordSynced = false,
    ),
    KUGOU(
        id = "kugou",
        label = "KuGou",
        detail = "Line-synced LRC matched by track hash and duration",
        wordSynced = false,
    ),
    LRCLIB(
        id = "lrclib",
        label = "LRCLIB",
        detail = "Final community line-synced LRC fallback",
        wordSynced = false,
    );

    companion object {
        val offered: List<LyricsSource> = entries

        fun byId(id: String?): LyricsSource? =
            id?.let { needle -> entries.firstOrNull { it.id.equals(needle, ignoreCase = true) || it.label.equals(needle, ignoreCase = true) } }
    }
}
