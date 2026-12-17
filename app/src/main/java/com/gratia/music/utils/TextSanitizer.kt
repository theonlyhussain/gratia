package com.gratia.music.utils

/**
 * Removes Unicode emojis, pictographs, presentation variation selectors,
 * skin-tone modifiers, keycaps, and ZWJ sequences from UI headings such as
 * seasonal Home shelf titles (e.g. `"Cozy Season ☕"` -> `"Cozy Season"`).
 */
object TextSanitizer {

    private val MULTI_SPACE = Regex("""\s{2,}""")

    fun stripEmojis(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (!isEmojiOrFormatCodePoint(cp)) {
                sb.appendCodePoint(cp)
            } else if (sb.isNotEmpty() && sb[sb.length - 1] != ' ') {
                // Preserve word boundary if an emoji sat tightly between words ("Cozy☕Season")
                val nextIndex = i + charCount
                if (nextIndex < input.length) {
                    val nextCp = input.codePointAt(nextIndex)
                    if (!isEmojiOrFormatCodePoint(nextCp) && !Character.isWhitespace(nextCp)) {
                        sb.append(' ')
                    }
                }
            }
            i += charCount
        }
        return MULTI_SPACE.replace(sb.toString().trim(), " ")
    }

    private fun isEmojiOrFormatCodePoint(cp: Int): Boolean = when (cp) {
        // Zero-width joiner, variation selectors, combining enclosing keycap
        0x200D, 0xFE0E, 0xFE0F, 0x20E3 -> true
        // Copyright/Registered/TM are standard text punctuation; exclude.
        // Basic pictographs & weather/season symbols
        in 0x2190..0x21FF,
        in 0x2300..0x23FF,
        in 0x25A0..0x27BF,
        in 0x2934..0x2935,
        in 0x2B05..0x2B55,
        in 0x3030..0x303D,
        in 0x3297..0x3299 -> true
        // Supplementary emoji planes (Emoticons, Transport/Map, Alchemical, Pictographs, Flags, Skin Tones, Tags)
        in 0x1F000..0x1FAFF,
        in 0xE0020..0xE007F -> true
        else -> false
    }
}
