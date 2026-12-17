/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.download

import android.util.Base64
import android.util.Log
import com.gratia.music.lyrics.WORD_LYRICS_FIELD
import com.gratia.music.utils.ArtistParser
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Container-level audio metadata & artwork tagger executed on staged downloads
 * before promoting into MediaStore / persistent storage.
 *
 * Supports:
 * - MP4 / M4A (`moov/udta/meta/ilst` with safe `stco`/`co64` offset shifting)
 * - MP3 (ID3v2.3 `TIT2`, `TPE1`, `TALB`, `TCON`, `USLT`, `TXXX`, `APIC`)
 * - FLAC (`VORBIS_COMMENT` + `PICTURE` blocks preserving `STREAMINFO` & audio frames)
 * - WebM / Matroska (appended EBML `Tags` matching `EmbeddedLyrics.matroska`)
 * - Ogg / Opus (`OpusTags` / Vorbis comment page rewriting with CRC-32 recalculation)
 */
object MediaTagger {

    private const val TAG = "MediaTagger"
    const val TRACK_ID_FIELD = "Gratia_TRACK_ID"

    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val FLAC_MAGIC = "fLaC".toByteArray(Charsets.US_ASCII)
    private val MATROSKA_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
    private val OGG_MAGIC = "OggS".toByteArray(Charsets.US_ASCII)
    private val ID3_MAGIC = "ID3".toByteArray(Charsets.US_ASCII)

    data class AudioTagMetadata(
        val title: String,
        val artist: String,
        val album: String? = null,
        val genre: String? = null,
        val lyricsPlainLrc: String? = null,
        val lyricsEnhancedLrc: String? = null,
        val gratiaTrackId: String? = null,
        val coverArtworkBytes: ByteArray? = null,
    )

    private fun cleanMeta(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotBlank() && !ArtistParser.isUnknownArtistName(it) }

    fun tagAudioFile(
        file: File,
        extension: String,
        metadata: AudioTagMetadata,
    ): Boolean {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return false
        return try {
            val bytes = file.readBytes()
            val tagged = tagBytes(bytes, extension, metadata) ?: return false
            val tmp = File(file.parentFile, "${file.name}.tagtmp")
            tmp.writeBytes(tagged)
            if (tmp.length() <= 0L) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Tagging failed for ${file.name} ($extension): ${e.message}") }
            false
        }
    }

    internal fun tagBytes(
        bytes: ByteArray,
        extension: String,
        metadata: AudioTagMetadata,
    ): ByteArray? {
        val ext = extension.lowercase().trimStart('.')
        return when {
            isMp4(bytes) || ext in setOf("m4a", "mp4", "aac") && isMp4(bytes) -> tagMp4(bytes, metadata)
            bytes.startsWith(FLAC_MAGIC) || ext == "flac" && bytes.startsWith(FLAC_MAGIC) -> tagFlac(bytes, metadata)
            bytes.startsWith(ID3_MAGIC) || (ext == "mp3" && isMp3Frames(bytes)) -> tagMp3(bytes, metadata)
            bytes.startsWith(MATROSKA_MAGIC) || ext == "webm" && bytes.startsWith(MATROSKA_MAGIC) -> tagMatroska(bytes, metadata)
            bytes.startsWith(OGG_MAGIC) || ext == "ogg" && bytes.startsWith(OGG_MAGIC) -> tagOgg(bytes, metadata)
            else -> null
        }
    }

    /**
     * Reads our embedded [TRACK_ID_FIELD] back from an audio file when present so
     * MediaStore scans can match downloaded tracks cleanly even after database loss.
     */
    data class EmbeddedCredits(
        val isrc: String? = null,
        val contributors: List<Pair<String, List<String>>> = emptyList(),
    )

    fun readEmbeddedTrackId(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            readFileHeaderBytes(file)?.let(::readEmbeddedTrackIdFromBytes)
        }.getOrNull()
    }

    fun readEmbeddedCredits(file: File): EmbeddedCredits {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return EmbeddedCredits()
        return runCatching {
            readFileHeaderBytes(file)?.let(::readEmbeddedCreditsFromBytes) ?: EmbeddedCredits()
        }.getOrDefault(EmbeddedCredits())
    }

    private fun readFileHeaderBytes(file: File): ByteArray? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        val cap = minOf(file.length(), 8L * 1024L * 1024L).toInt()
        if (cap <= 0) return null
        return file.inputStream().use { input ->
            val buf = ByteArray(cap)
            var read = 0
            while (read < cap) {
                val n = input.read(buf, read, cap - read)
                if (n <= 0) break
                read += n
            }
            if (read == cap) buf else buf.copyOf(read)
        }
    }

    internal fun readEmbeddedCreditsFromBytes(bytes: ByteArray): EmbeddedCredits {
        return when {
            bytes.startsWith(ID3_MAGIC) -> readCreditsFromId3(bytes)
            bytes.startsWith(FLAC_MAGIC) -> {
                val entries = readAllVorbisCommentsFromFlac(bytes)
                parseVorbisCredits(entries)
            }
            bytes.startsWith(OGG_MAGIC) -> {
                val entries = readAllVorbisCommentsFromOgg(bytes)
                parseVorbisCredits(entries)
            }
            isMp4(bytes) -> readCreditsFromMp4(bytes)
            else -> EmbeddedCredits()
        }
    }

    private fun splitCreditNames(raw: String): List<String> =
        raw.split(Regex("[,;/|]+|\\s+and\\s+|\\s*&\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotBlank() && !ArtistParser.isUnknownArtistName(it) }

    private fun mergeCreditMap(
        target: LinkedHashMap<String, LinkedHashSet<String>>,
        role: String,
        rawValue: String?,
    ) {
        if (rawValue.isNullOrBlank()) return
        splitCreditNames(rawValue).forEach { person ->
            target.getOrPut(person) { LinkedHashSet() }.add(role)
        }
    }

    private fun parseRolePairsToMap(
        target: LinkedHashMap<String, LinkedHashSet<String>>,
        raw: String?,
    ) {
        if (raw.isNullOrBlank()) return
        val tokens = raw.split('\u0000', ';', '\n').map { it.trim() }.filter { it.isNotBlank() }
        // ID3v2.4 TIPL/TMCL or IPLS may store "role\0person\0role\0person" or "role:person"
        if (!raw.contains(':') && !raw.contains('(') && tokens.size >= 2 && tokens.size % 2 == 0) {
            var i = 0
            while (i + 1 < tokens.size) {
                val role = normalizeEmbeddedRole(tokens[i])
                val person = tokens[i + 1].trim()
                if (role != null && person.isNotBlank() && !ArtistParser.isUnknownArtistName(person)) {
                    target.getOrPut(person) { LinkedHashSet() }.add(role)
                }
                i += 2
            }
            return
        }
        for (token in tokens) {
            val match = Regex("""^([^:(\[]+)\s*(?:\(([^)]+)\)|:\s*(.+))$""").find(token)
            if (match != null) {
                val first = match.groupValues[1].trim()
                val second = (match.groupValues[2].ifBlank { match.groupValues[3] }).trim()
                val firstRole = normalizeEmbeddedRole(first)
                val secondRole = normalizeEmbeddedRole(second)
                when {
                    firstRole != null && second.isNotBlank() ->
                        splitCreditNames(second).forEach { target.getOrPut(it) { LinkedHashSet() }.add(firstRole) }
                    secondRole != null && first.isNotBlank() ->
                        splitCreditNames(first).forEach { target.getOrPut(it) { LinkedHashSet() }.add(secondRole) }
                }
            }
        }
    }

    private fun normalizeEmbeddedRole(rawRole: String): String? {
        val norm = rawRole.trim().lowercase()
        if (norm.isBlank()) return null
        return when {
            "master" in norm -> "Mastering Engineer"
            "mix" in norm -> "Mixing Engineer"
            "record" in norm && "engineer" in norm -> "Recording Engineer"
            "engineer" in norm -> "Recording Engineer"
            "produc" in norm -> "Producer"
            "arrang" in norm -> "Arranger"
            "lyric" in norm || "words" in norm -> "Lyrics"
            "songwrit" in norm || "writer" in norm -> "Songwriter"
            "compos" in norm -> "Composer"
            "perform" in norm || "vocal" in norm || "guitar" in norm || "drum" in norm ||
                "bass" in norm || "piano" in norm || "synth" in norm || "instrument" in norm -> "Performers"
            else -> null
        }
    }

    private fun readCreditsFromId3(bytes: ByteArray): EmbeddedCredits {
        val end = findId3v2End(bytes)
        val major = if (bytes.size >= 4) bytes[3].toInt() and 0xFF else 3
        val map = LinkedHashMap<String, LinkedHashSet<String>>()
        var isrc: String? = null
        var pos = 10
        while (pos + 10 <= end) {
            val frameId = String(bytes, pos, 4, Charsets.US_ASCII)
            if (frameId.all { it == '\u0000' }) break
            val frameSize = if (major >= 4) {
                ((bytes[pos + 4].toInt() and 0x7F) shl 21) or
                    ((bytes[pos + 5].toInt() and 0x7F) shl 14) or
                    ((bytes[pos + 6].toInt() and 0x7F) shl 7) or
                    (bytes[pos + 7].toInt() and 0x7F)
            } else {
                readU32(bytes, pos + 4).toInt()
            }
            val bodyStart = pos + 10
            if (frameSize <= 0 || bodyStart + frameSize > end) break
            if (frameSize > 1 && frameId.startsWith("T")) {
                val enc = bytes[bodyStart].toInt() and 0xFF
                val raw = bytes.copyOfRange(bodyStart + 1, bodyStart + frameSize)
                if (frameId == "TXXX") {
                    val pair = decodeId3Pair(enc, raw)
                    val desc = pair?.first?.trim().orEmpty()
                    val value = pair?.second?.trim().orEmpty()
                    if (desc.equals("ISRC", ignoreCase = true) && value.isNotBlank()) {
                        isrc = isrc ?: value.uppercase()
                    } else if (value.isNotBlank()) {
                        normalizeEmbeddedRole(desc)?.let { role -> mergeCreditMap(map, role, value) }
                    }
                } else {
                    val text = decodeId3Text(enc, raw)?.trim().orEmpty()
                    if (text.isNotBlank()) {
                        when (frameId) {
                            "TSRC" -> isrc = isrc ?: text.replace("-", "").replace(" ", "").uppercase()
                            "TCOM" -> mergeCreditMap(map, "Composer", text)
                            "TEXT" -> mergeCreditMap(map, "Lyrics", text)
                            "TPE3" -> mergeCreditMap(map, "Performers", text)
                            "TIPL", "IPLS" -> parseRolePairsToMap(map, text)
                            "TMCL" -> mergeCreditMap(map, "Performers", text)
                        }
                    }
                }
            } else if (frameId == "IPLS" && frameSize > 1) {
                val enc = bytes[bodyStart].toInt() and 0xFF
                val raw = bytes.copyOfRange(bodyStart + 1, bodyStart + frameSize)
                parseRolePairsToMap(map, decodeId3Text(enc, raw))
            }
            pos = bodyStart + frameSize
        }
        return EmbeddedCredits(
            isrc = isrc?.takeIf { it.length == 12 },
            contributors = map.entries.map { it.key to it.value.toList() },
        )
    }

    private fun readAllVorbisCommentsFromFlac(bytes: ByteArray): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val len = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val start = pos + 4
            if (start + len > bytes.size) break
            if (blockType == 4) {
                var p = start
                val end = start + len
                fun readLe(): Int? {
                    if (p + 4 > end) return null
                    val v = (bytes[p].toInt() and 0xFF) or
                        ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[p + 2].toInt() and 0xFF) shl 16) or
                        ((bytes[p + 3].toInt() and 0xFF) shl 24)
                    p += 4
                    return v
                }
                val vendorLen = readLe() ?: break
                p += vendorLen
                val count = readLe() ?: break
                repeat(count.coerceAtMost(4_096)) {
                    val l = readLe() ?: return result
                    if (l < 0 || p + l > end) return result
                    val entry = String(bytes, p, l, Charsets.UTF_8)
                    p += l
                    if ('=' in entry) {
                        result.add(entry.substringBefore('=').trim() to entry.substringAfter('=').trim())
                    }
                }
            }
            if (isLast) break
            pos = start + len
        }
        return result
    }

    private fun readAllVorbisCommentsFromOgg(bytes: ByteArray): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        val page0Len = oggPageLength(bytes, 0) ?: return result
        val page1Len = oggPageLength(bytes, page0Len) ?: return result
        val segCount = bytes[page0Len + 26].toInt() and 0xFF
        val headerLen = 27 + segCount
        val payload = bytes.copyOfRange(page0Len + headerLen, page0Len + page1Len)
        val header = "OpusTags".toByteArray(Charsets.US_ASCII)
        var p = if (payload.startsWith(header)) header.size else return result
        fun readLe(): Int? {
            if (p + 4 > payload.size) return null
            val v = (payload[p].toInt() and 0xFF) or
                ((payload[p + 1].toInt() and 0xFF) shl 8) or
                ((payload[p + 2].toInt() and 0xFF) shl 16) or
                ((payload[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        val vendorLen = readLe() ?: return result
        p += vendorLen
        val count = readLe() ?: return result
        repeat(count.coerceAtMost(4_096)) {
            val l = readLe() ?: return result
            if (l < 0 || p + l > payload.size) return result
            val entry = String(payload, p, l, Charsets.UTF_8)
            p += l
            if ('=' in entry) {
                result.add(entry.substringBefore('=').trim() to entry.substringAfter('=').trim())
            }
        }
        return result
    }

    private fun parseVorbisCredits(entries: List<Pair<String, String>>): EmbeddedCredits {
        val map = LinkedHashMap<String, LinkedHashSet<String>>()
        var isrc: String? = null
        entries.forEach { (key, value) ->
            if (value.isBlank()) return@forEach
            val k = key.uppercase()
            when {
                k == "ISRC" -> isrc = isrc ?: value.replace("-", "").replace(" ", "").uppercase()
                k == "COMPOSER" -> mergeCreditMap(map, "Composer", value)
                k == "LYRICIST" -> mergeCreditMap(map, "Lyrics", value)
                k == "SONGWRITER" || k == "WRITER" || k == "AUTHOR" -> mergeCreditMap(map, "Songwriter", value)
                k == "PRODUCER" -> mergeCreditMap(map, "Producer", value)
                k == "ARRANGER" -> mergeCreditMap(map, "Arranger", value)
                k == "PERFORMER" -> mergeCreditMap(map, "Performers", value)
                k == "MIXER" || k == "MIXING ENGINEER" -> mergeCreditMap(map, "Mixing Engineer", value)
                k == "MASTERING ENGINEER" || k == "MASTERING" -> mergeCreditMap(map, "Mastering Engineer", value)
                k == "ENGINEER" || k == "RECORDING ENGINEER" -> mergeCreditMap(map, "Recording Engineer", value)
            }
        }
        return EmbeddedCredits(
            isrc = isrc?.takeIf { it.length == 12 },
            contributors = map.entries.map { it.key to it.value.toList() },
        )
    }

    private fun readCreditsFromMp4(bytes: ByteArray): EmbeddedCredits {
        val moov = findMp4TopBox(bytes, "moov") ?: return EmbeddedCredits()
        val map = LinkedHashMap<String, LinkedHashSet<String>>()
        val isrc = extractMp4FreeformValue(bytes, moov.first, moov.second, "ISRC")
            ?.replace("-", "")?.replace(" ", "")?.uppercase()
            ?.takeIf { it.length == 12 }
        extractMp4FreeformValue(bytes, moov.first, moov.second, "COMPOSER")?.let { mergeCreditMap(map, "Composer", it) }
        extractMp4FreeformValue(bytes, moov.first, moov.second, "LYRICIST")?.let { mergeCreditMap(map, "Lyrics", it) }
        extractMp4FreeformValue(bytes, moov.first, moov.second, "PRODUCER")?.let { mergeCreditMap(map, "Producer", it) }
        extractMp4FreeformValue(bytes, moov.first, moov.second, "ENGINEER")?.let { mergeCreditMap(map, "Recording Engineer", it) }
        // Standard iTunes composer atom: ©wrt (0xA9 'w' 'r' 't')
        val wrtMarker = byteArrayOf(0xA9.toByte(), 'w'.code.toByte(), 'r'.code.toByte(), 't'.code.toByte())
        var searchAt = moov.first
        while (true) {
            val found = indexOfBytes(bytes, wrtMarker, searchAt, moov.second) ?: break
            val data = indexOfBytes(bytes, "data".toByteArray(Charsets.ISO_8859_1), found, moov.second)
            if (data != null && data - 4 >= moov.first && data + 12 <= moov.second) {
                val size = readU32(bytes, data - 4).toInt()
                if (size > 16 && (data - 4) + size <= moov.second && readU32(bytes, data + 4).toInt() == 1) {
                    val v = String(bytes, data + 12, (data - 4) + size - (data + 12), Charsets.UTF_8).trim()
                    mergeCreditMap(map, "Composer", v)
                    break
                }
            }
            searchAt = found + wrtMarker.size
        }
        return EmbeddedCredits(
            isrc = isrc,
            contributors = map.entries.map { it.key to it.value.toList() },
        )
    }

    internal fun readEmbeddedTrackIdFromBytes(bytes: ByteArray): String? {
        val needle = TRACK_ID_FIELD.toByteArray(Charsets.UTF_8)
        return when {
            isMp4(bytes) -> {
                val moov = findMp4TopBox(bytes, "moov") ?: return null
                extractMp4FreeformValue(bytes, moov.first, moov.second, TRACK_ID_FIELD)
            }
            bytes.startsWith(FLAC_MAGIC) -> readVorbisCommentFieldFromFlac(bytes, TRACK_ID_FIELD)
            bytes.startsWith(OGG_MAGIC) -> readVorbisCommentFieldFromOgg(bytes, TRACK_ID_FIELD)
            bytes.startsWith(ID3_MAGIC) -> readTxxxFromId3(bytes, TRACK_ID_FIELD)
            bytes.startsWith(MATROSKA_MAGIC) -> {
                val idx = indexOfBytes(bytes, needle, 0, bytes.size) ?: return null
                val strIdx = indexOfBytes(bytes, byteArrayOf(0x44, 0x87.toByte()), idx, bytes.size) ?: return null
                val (vLen, vWidth) = readEbmlVint(bytes, strIdx + 2) ?: return null
                val valStart = strIdx + 2 + vWidth
                if (vLen <= 0 || valStart + vLen > bytes.size) return null
                String(bytes, valStart, vLen.toInt(), Charsets.UTF_8).trim().takeIf { it.isNotBlank() }
            }
            else -> null
        }
    }

    // ── MP4 / M4A ──────────────────────────────────────────────────────────

    private fun tagMp4(bytes: ByteArray, metadata: AudioTagMetadata): ByteArray? {
        val topBoxes = parseMp4Boxes(bytes, 0, bytes.size) ?: return null
        val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return null

        val moovChildren = parseMp4Boxes(bytes, moovBox.payloadStart, moovBox.end) ?: return null
        val nonUdtaChildren = moovChildren.filterNot { it.type == "udta" }
        val existingUdta = moovChildren.firstOrNull { it.type == "udta" }

        val newIlst = buildMp4Ilst(metadata)
        val newMeta = buildMp4FullBox("meta", buildMp4Hdlr() + newIlst)
        val preservedUdtaOther = existingUdta?.let { udta ->
            parseMp4Boxes(bytes, udta.payloadStart, udta.end)
                ?.filterNot { it.type == "meta" }
                ?.map { bytes.copyOfRange(it.start, it.end) }
        }.orEmpty()
        val newUdta = buildMp4Box("udta", preservedUdtaOther.concat() + newMeta)

        val rawNewMoovBody = nonUdtaChildren.map { bytes.copyOfRange(it.start, it.end) }.concat() + newUdta
        val oldMoovEnd = moovBox.end
        val rawNewMoov = buildMp4Box("moov", rawNewMoovBody)
        val sizeDelta = rawNewMoov.size.toLong() - (moovBox.end - moovBox.start).toLong()

        val patchedNewMoov = if (sizeDelta != 0L) {
            shiftMp4ChunkOffsetsInBox(rawNewMoov, oldMoovEnd.toLong(), sizeDelta)
        } else {
            rawNewMoov
        }

        val out = ByteArrayOutputStream(bytes.size + sizeDelta.toInt().coerceAtLeast(0))
        out.write(bytes, 0, moovBox.start)
        out.write(patchedNewMoov)
        out.write(bytes, moovBox.end, bytes.size - moovBox.end)
        return out.toByteArray()
    }

    private fun shiftMp4ChunkOffsetsInBox(moovBytes: ByteArray, oldMoovEnd: Long, delta: Long): ByteArray {
        val result = moovBytes.copyOf()
        val headerSize = if (readU32(result, 0) == 1L) 16 else 8
        shiftOffsetsRecursive(result, headerSize, result.size, oldMoovEnd, delta)
        return result
    }

    private fun shiftOffsetsRecursive(
        buf: ByteArray,
        start: Int,
        end: Int,
        oldMoovEnd: Long,
        delta: Long,
    ) {
        val boxes = parseMp4Boxes(buf, start, end) ?: return
        for (box in boxes) {
            when (box.type) {
                "trak", "mdia", "minf", "stbl" -> {
                    shiftOffsetsRecursive(buf, box.payloadStart, box.end, oldMoovEnd, delta)
                }
                "stco" -> {
                    val pos = box.payloadStart
                    if (pos + 8 <= box.end) {
                        val count = readU32(buf, pos + 4).toInt()
                        var off = pos + 8
                        for (i in 0 until count) {
                            if (off + 4 > box.end) break
                            val cur = readU32(buf, off)
                            if (cur >= oldMoovEnd) {
                                writeU32(buf, off, (cur + delta).coerceAtLeast(0L))
                            }
                            off += 4
                        }
                    }
                }
                "co64" -> {
                    val pos = box.payloadStart
                    if (pos + 8 <= box.end) {
                        val count = readU32(buf, pos + 4).toInt()
                        var off = pos + 8
                        for (i in 0 until count) {
                            if (off + 8 > box.end) break
                            val cur = readU64(buf, off)
                            if (cur >= oldMoovEnd) {
                                writeU64(buf, off, (cur + delta).coerceAtLeast(0L))
                            }
                            off += 8
                        }
                    }
                }
            }
        }
    }

    private fun buildMp4Ilst(metadata: AudioTagMetadata): ByteArray {
        val items = ByteArrayOutputStream()
        cleanMeta(metadata.title)?.let { items.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte()), it)) }
        cleanMeta(metadata.artist)?.let { items.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte()), it)) }
        cleanMeta(metadata.album)?.let { items.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte()), it)) }
        cleanMeta(metadata.genre)?.let { items.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'g'.code.toByte(), 'e'.code.toByte(), 'n'.code.toByte()), it)) }
        cleanMeta(metadata.gratiaTrackId)?.let { items.write(buildMp4FreeformItem(TRACK_ID_FIELD, it)) }
        metadata.coverArtworkBytes?.takeIf { it.isNotEmpty() }?.let { artBytes ->
            val typeCode = if (artBytes.startsWith(PNG_MAGIC)) 14 else 13
            items.write(buildMp4Box("covr", buildMp4DataBox(typeCode, artBytes)))
        }
        metadata.lyricsPlainLrc?.takeIf { it.isNotBlank() }?.let { lrc ->
            items.write(buildMp4TextItem(byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()), lrc))
        }
        // EmbeddedLyrics stops at the end of moov and prefers WORD_LYRICS_FIELD
        metadata.lyricsEnhancedLrc?.takeIf { it.isNotBlank() }?.let { enh ->
            items.write(buildMp4FreeformItem(WORD_LYRICS_FIELD, enh))
        }
        return buildMp4Box("ilst", items.toByteArray())
    }

    private fun buildMp4Hdlr(): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(ByteArray(4)) // version/flags
        body.write(ByteArray(4)) // pre_defined
        body.write("mdir".toByteArray(Charsets.ISO_8859_1))
        body.write("appl".toByteArray(Charsets.ISO_8859_1))
        body.write(ByteArray(12)) // reserved
        body.write(0) // empty name null terminator
        return buildMp4Box("hdlr", body.toByteArray())
    }

    private fun buildMp4TextItem(typeBytes: ByteArray, value: String): ByteArray =
        buildMp4Box(typeBytes, buildMp4DataBox(1, value.toByteArray(Charsets.UTF_8)))

    private fun buildMp4FreeformItem(name: String, value: String): ByteArray {
        val meanBox = buildMp4FullBox("mean", "com.apple.iTunes".toByteArray(Charsets.UTF_8))
        val nameBox = buildMp4FullBox("name", name.toByteArray(Charsets.UTF_8))
        val dataBox = buildMp4DataBox(1, value.toByteArray(Charsets.UTF_8))
        return buildMp4Box("----", meanBox + nameBox + dataBox)
    }

    private fun buildMp4DataBox(typeCode: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        val hdr = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
        hdr.putInt(typeCode)
        hdr.putInt(0) // locale
        out.write(hdr.array())
        out.write(payload)
        return buildMp4Box("data", out.toByteArray())
    }

    private fun buildMp4FullBox(type: String, payload: ByteArray): ByteArray =
        buildMp4Box(type, ByteArray(4) + payload)

    private fun buildMp4Box(type: String, payload: ByteArray): ByteArray =
        buildMp4Box(type.toByteArray(Charsets.ISO_8859_1), payload)

    private fun buildMp4Box(typeBytes: ByteArray, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        writeU32(out, 0, (8 + payload.size).toLong())
        System.arraycopy(typeBytes, 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private data class Mp4Box(val type: String, val start: Int, val payloadStart: Int, val end: Int)

    private fun parseMp4Boxes(bytes: ByteArray, from: Int, limit: Int): List<Mp4Box>? {
        val boxes = mutableListOf<Mp4Box>()
        var pos = from
        while (pos + 8 <= limit) {
            val declared = readU32(bytes, pos)
            var headerLen = 8
            var size = declared
            if (declared == 1L) {
                if (pos + 16 > limit) return null
                size = readU64(bytes, pos + 8)
                headerLen = 16
            } else if (declared == 0L) {
                size = (limit - pos).toLong()
            }
            if (size < headerLen || pos + size > limit) return null
            val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            val end = (pos + size).toInt()
            boxes.add(Mp4Box(type, pos, pos + headerLen, end))
            pos = end
        }
        return boxes
    }

    private fun findMp4TopBox(bytes: ByteArray, target: String): Pair<Int, Int>? {
        val boxes = parseMp4Boxes(bytes, 0, bytes.size) ?: return null
        val box = boxes.firstOrNull { it.type == target } ?: return null
        return box.start to box.end
    }

    private fun extractMp4FreeformValue(bytes: ByteArray, from: Int, endExclusive: Int, fieldName: String): String? {
        val marker = fieldName.toByteArray(Charsets.UTF_8)
        var at = from
        while (true) {
            val found = indexOfBytes(bytes, marker, at, endExclusive) ?: return null
            val data = indexOfBytes(bytes, "data".toByteArray(Charsets.ISO_8859_1), found, endExclusive) ?: return null
            val boxStart = data - 4
            if (boxStart >= from && data + 12 <= endExclusive) {
                val size = readU32(bytes, boxStart).toInt()
                if (size > 16 && boxStart + size <= endExclusive && readU32(bytes, data + 4).toInt() == 1) {
                    return String(bytes, data + 12, boxStart + size - (data + 12), Charsets.UTF_8)
                        .trim().takeIf { it.isNotBlank() }
                }
            }
            at = found + marker.size
        }
    }

    // ── FLAC ───────────────────────────────────────────────────────────────

    private fun tagFlac(bytes: ByteArray, metadata: AudioTagMetadata): ByteArray? {
        if (!bytes.startsWith(FLAC_MAGIC)) return null
        var pos = 4
        val keptBlocks = mutableListOf<Pair<Int, ByteArray>>()
        var audioOffset = -1

        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val len = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val dataStart = pos + 4
            if (dataStart + len > bytes.size) return null

            if (blockType != 4 && blockType != 1 && !(blockType == 6 && metadata.coverArtworkBytes?.isNotEmpty() == true)) {
                keptBlocks.add(blockType to bytes.copyOfRange(dataStart, dataStart + len))
            }
            pos = dataStart + len
            if (isLast) {
                audioOffset = pos
                break
            }
        }
        if (audioOffset < 0) return null

        val vorbisPayload = buildVorbisCommentPayload(metadata)
        val outBlocks = mutableListOf<Pair<Int, ByteArray>>()
        outBlocks.addAll(keptBlocks)
        outBlocks.add(4 to vorbisPayload)
        metadata.coverArtworkBytes?.takeIf { it.isNotEmpty() }?.let { art ->
            outBlocks.add(6 to buildFlacPictureBlock(art))
        }

        val out = ByteArrayOutputStream(bytes.size + vorbisPayload.size + (metadata.coverArtworkBytes?.size ?: 0))
        out.write(FLAC_MAGIC)
        outBlocks.forEachIndexed { index, (type, data) ->
            val lastFlag = if (index == outBlocks.lastIndex) 0x80 else 0x00
            out.write(lastFlag or (type and 0x7F))
            out.write((data.size ushr 16) and 0xFF)
            out.write((data.size ushr 8) and 0xFF)
            out.write(data.size and 0xFF)
            out.write(data)
        }
        out.write(bytes, audioOffset, bytes.size - audioOffset)
        return out.toByteArray()
    }

    private fun buildVorbisCommentPayload(metadata: AudioTagMetadata): ByteArray {
        val entries = mutableListOf<String>()
        cleanMeta(metadata.title)?.let { entries += "TITLE=$it" }
        cleanMeta(metadata.artist)?.let { entries += "ARTIST=$it" }
        cleanMeta(metadata.album)?.let { entries += "ALBUM=$it" }
        cleanMeta(metadata.genre)?.let { entries += "GENRE=$it" }
        cleanMeta(metadata.gratiaTrackId)?.let { entries += "$TRACK_ID_FIELD=$it" }
        metadata.lyricsPlainLrc?.takeIf { it.isNotBlank() }?.let { entries += "LYRICS=$it" }
        metadata.lyricsEnhancedLrc?.takeIf { it.isNotBlank() }?.let { entries += "$WORD_LYRICS_FIELD=$it" }

        val vendor = "Gratia".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        fun writeU32Le(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        writeU32Le(vendor.size)
        out.write(vendor)
        writeU32Le(entries.size)
        for (entry in entries) {
            val eBytes = entry.toByteArray(Charsets.UTF_8)
            writeU32Le(eBytes.size)
            out.write(eBytes)
        }
        return out.toByteArray()
    }

    private fun buildFlacPictureBlock(artBytes: ByteArray): ByteArray {
        val mime = (if (artBytes.startsWith(PNG_MAGIC)) "image/png" else "image/jpeg").toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream(32 + mime.size + artBytes.size)
        val dos = DataOutputStream(out)
        dos.writeInt(3) // Front Cover
        dos.writeInt(mime.size)
        dos.write(mime)
        dos.writeInt(0) // description len
        dos.writeInt(0) // width
        dos.writeInt(0) // height
        dos.writeInt(0) // depth
        dos.writeInt(0) // colors
        dos.writeInt(artBytes.size)
        dos.write(artBytes)
        dos.flush()
        return out.toByteArray()
    }

    private fun readVorbisCommentFieldFromFlac(bytes: ByteArray, fieldName: String): String? {
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val len = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            val start = pos + 4
            if (start + len > bytes.size) return null
            if (blockType == 4) {
                var p = start
                val end = start + len
                fun readLe(): Int? {
                    if (p + 4 > end) return null
                    val v = (bytes[p].toInt() and 0xFF) or
                        ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[p + 2].toInt() and 0xFF) shl 16) or
                        ((bytes[p + 3].toInt() and 0xFF) shl 24)
                    p += 4
                    return v
                }
                val vendorLen = readLe() ?: return null
                p += vendorLen
                val count = readLe() ?: return null
                repeat(count.coerceAtMost(4_096)) {
                    val l = readLe() ?: return null
                    if (l < 0 || p + l > end) return null
                    val entry = String(bytes, p, l, Charsets.UTF_8)
                    p += l
                    if (entry.substringBefore('=').equals(fieldName, ignoreCase = true)) {
                        return entry.substringAfter('=', "").trim().takeIf { it.isNotBlank() }
                    }
                }
            }
            if (isLast) return null
            pos = start + len
        }
        return null
    }

    // ── MP3 (ID3v2.3) ──────────────────────────────────────────────────────

    private fun tagMp3(bytes: ByteArray, metadata: AudioTagMetadata): ByteArray? {
        val audioOffset = findId3v2End(bytes)
        if (audioOffset < 0 || audioOffset >= bytes.size) return null

        val frames = ByteArrayOutputStream()
        cleanMeta(metadata.title)?.let { frames.write(buildId3TextFrame("TIT2", it)) }
        cleanMeta(metadata.artist)?.let { frames.write(buildId3TextFrame("TPE1", it)) }
        cleanMeta(metadata.album)?.let { frames.write(buildId3TextFrame("TALB", it)) }
        cleanMeta(metadata.genre)?.let { frames.write(buildId3TextFrame("TCON", it)) }
        cleanMeta(metadata.gratiaTrackId)?.let { frames.write(buildId3TxxxFrame(TRACK_ID_FIELD, it)) }
        metadata.lyricsPlainLrc?.takeIf { it.isNotBlank() }?.let { frames.write(buildId3UsltFrame(it)) }
        metadata.lyricsEnhancedLrc?.takeIf { it.isNotBlank() }?.let { frames.write(buildId3TxxxFrame(WORD_LYRICS_FIELD, it)) }
        metadata.coverArtworkBytes?.takeIf { it.isNotEmpty() }?.let { frames.write(buildId3ApicFrame(it)) }

        val frameBytes = frames.toByteArray()
        val out = ByteArrayOutputStream(10 + frameBytes.size + (bytes.size - audioOffset))
        out.write(ID3_MAGIC)
        out.write(3) // ID3v2.3
        out.write(0)
        out.write(0)
        writeSynchsafe32(out, frameBytes.size)
        out.write(frameBytes)
        out.write(bytes, audioOffset, bytes.size - audioOffset)
        return out.toByteArray()
    }

    private fun findId3v2End(bytes: ByteArray): Int {
        if (!bytes.startsWith(ID3_MAGIC) || bytes.size < 10) return 0
        val flags = bytes[5].toInt() and 0xFF
        val size = ((bytes[6].toInt() and 0x7F) shl 21) or
            ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or
            (bytes[9].toInt() and 0x7F)
        val footerSize = if ((flags and 0x10) != 0) 10 else 0
        return (10 + size + footerSize).coerceAtMost(bytes.size)
    }

    private fun buildId3TextFrame(id: String, value: String): ByteArray {
        val textBytes = value.toByteArray(Charsets.UTF_16LE)
        val payload = ByteArray(3 + textBytes.size)
        payload[0] = 1 // UTF-16 with BOM
        payload[1] = 0xFF.toByte()
        payload[2] = 0xFE.toByte()
        System.arraycopy(textBytes, 0, payload, 3, textBytes.size)
        return wrapId3v23Frame(id, payload)
    }

    private fun buildId3TxxxFrame(desc: String, value: String): ByteArray {
        val descBytes = desc.toByteArray(Charsets.UTF_16LE)
        val valBytes = value.toByteArray(Charsets.UTF_16LE)
        val out = ByteArrayOutputStream(7 + descBytes.size + valBytes.size)
        out.write(1) // UTF-16
        out.write(0xFF)
        out.write(0xFE)
        out.write(descBytes)
        out.write(0)
        out.write(0)
        out.write(0xFF)
        out.write(0xFE)
        out.write(valBytes)
        return wrapId3v23Frame("TXXX", out.toByteArray())
    }

    private fun buildId3UsltFrame(lyrics: String): ByteArray {
        val lyrBytes = lyrics.toByteArray(Charsets.UTF_16LE)
        val out = ByteArrayOutputStream(10 + lyrBytes.size)
        out.write(1) // UTF-16
        out.write("eng".toByteArray(Charsets.US_ASCII))
        out.write(0xFF)
        out.write(0xFE)
        out.write(0) // empty description null terminator (UTF-16)
        out.write(0)
        out.write(0xFF)
        out.write(0xFE)
        out.write(lyrBytes)
        return wrapId3v23Frame("USLT", out.toByteArray())
    }

    private fun buildId3ApicFrame(artBytes: ByteArray): ByteArray {
        val mime = (if (artBytes.startsWith(PNG_MAGIC)) "image/png" else "image/jpeg").toByteArray(Charsets.ISO_8859_1)
        val out = ByteArrayOutputStream(4 + mime.size + artBytes.size)
        out.write(0) // ISO-8859-1 description
        out.write(mime)
        out.write(0)
        out.write(3) // Cover (front)
        out.write(0) // empty description null
        out.write(artBytes)
        return wrapId3v23Frame("APIC", out.toByteArray())
    }

    private fun wrapId3v23Frame(id: String, payload: ByteArray): ByteArray {
        val out = ByteArray(10 + payload.size)
        System.arraycopy(id.toByteArray(Charsets.US_ASCII), 0, out, 0, 4)
        writeU32(out, 4, payload.size.toLong())
        out[8] = 0
        out[9] = 0
        System.arraycopy(payload, 0, out, 10, payload.size)
        return out
    }

    private fun writeSynchsafe32(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 21) and 0x7F)
        out.write((value ushr 14) and 0x7F)
        out.write((value ushr 7) and 0x7F)
        out.write(value and 0x7F)
    }

    private fun readTxxxFromId3(bytes: ByteArray, fieldName: String): String? {
        val end = findId3v2End(bytes)
        val major = if (bytes.size >= 4) bytes[3].toInt() and 0xFF else 3
        var pos = 10
        while (pos + 10 <= end) {
            val frameId = String(bytes, pos, 4, Charsets.US_ASCII)
            if (frameId.all { it == '\u0000' }) break
            val frameSize = if (major >= 4) {
                ((bytes[pos + 4].toInt() and 0x7F) shl 21) or
                    ((bytes[pos + 5].toInt() and 0x7F) shl 14) or
                    ((bytes[pos + 6].toInt() and 0x7F) shl 7) or
                    (bytes[pos + 7].toInt() and 0x7F)
            } else {
                readU32(bytes, pos + 4).toInt()
            }
            val bodyStart = pos + 10
            if (frameSize <= 0 || bodyStart + frameSize > end) break
            if (frameId == "TXXX" && frameSize > 2) {
                val enc = bytes[bodyStart].toInt() and 0xFF
                val raw = bytes.copyOfRange(bodyStart + 1, bodyStart + frameSize)
                val parsed = decodeId3Pair(enc, raw)
                if (parsed?.first.equals(fieldName, ignoreCase = true)) {
                    return parsed?.second?.trim()?.takeIf { it.isNotBlank() }
                }
            }
            pos = bodyStart + frameSize
        }
        return null
    }

    private fun decodeId3Pair(encoding: Int, raw: ByteArray): Pair<String, String>? {
        return when (encoding) {
            0 -> {
                val nul = raw.indexOf(0)
                if (nul < 0) null else String(raw, 0, nul, Charsets.ISO_8859_1) to
                    String(raw, nul + 1, raw.size - nul - 1, Charsets.ISO_8859_1)
            }
            3 -> {
                val nul = raw.indexOf(0)
                if (nul < 0) null else String(raw, 0, nul, Charsets.UTF_8) to
                    String(raw, nul + 1, raw.size - nul - 1, Charsets.UTF_8)
            }
            1, 2 -> {
                var i = 0
                while (i + 1 < raw.size) {
                    if (raw[i].toInt() == 0 && raw[i + 1].toInt() == 0) break
                    i += 2
                }
                if (i + 2 >= raw.size) return null
                val desc = decodeUtf16WithBom(raw.copyOfRange(0, i), defaultBe = encoding == 2)
                val value = decodeUtf16WithBom(raw.copyOfRange(i + 2, raw.size), defaultBe = encoding == 2)
                desc to value
            }
            else -> null
        }
    }

    private fun decodeId3Text(encoding: Int, raw: ByteArray): String? {
        if (raw.isEmpty()) return null
        return when (encoding) {
            0 -> String(raw, Charsets.ISO_8859_1).trimEnd('\u0000')
            3 -> String(raw, Charsets.UTF_8).trimEnd('\u0000')
            1, 2 -> decodeUtf16WithBom(raw, defaultBe = encoding == 2).trimEnd('\u0000')
            else -> String(raw, Charsets.UTF_8).trimEnd('\u0000')
        }
    }

    private fun decodeUtf16WithBom(bytes: ByteArray, defaultBe: Boolean): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return String(bytes, if (defaultBe) Charsets.UTF_16BE else Charsets.UTF_16LE)
    }

    // ── Matroska / WebM ────────────────────────────────────────────────────

    private fun tagMatroska(bytes: ByteArray, metadata: AudioTagMetadata): ByteArray? {
        if (!bytes.startsWith(MATROSKA_MAGIC)) return null
        val simpleTags = ByteArrayOutputStream()
        fun addSimpleTag(name: String, value: String?) {
            val clean = value?.takeIf { it.isNotBlank() } ?: return
            val nameEl = buildEbmlElement(byteArrayOf(0x45, 0xA3.toByte()), name.toByteArray(Charsets.UTF_8))
            val strEl = buildEbmlElement(byteArrayOf(0x44, 0x87.toByte()), clean.toByteArray(Charsets.UTF_8))
            simpleTags.write(buildEbmlElement(byteArrayOf(0x67, 0xC8.toByte()), nameEl + strEl))
        }
        addSimpleTag("TITLE", cleanMeta(metadata.title))
        addSimpleTag("ARTIST", cleanMeta(metadata.artist))
        addSimpleTag("ALBUM", cleanMeta(metadata.album))
        addSimpleTag("GENRE", cleanMeta(metadata.genre))
        addSimpleTag(TRACK_ID_FIELD, cleanMeta(metadata.gratiaTrackId))
        addSimpleTag("LYRICS", metadata.lyricsPlainLrc)
        addSimpleTag(WORD_LYRICS_FIELD, metadata.lyricsEnhancedLrc)

        val stBytes = simpleTags.toByteArray()
        if (stBytes.isEmpty()) return bytes
        val tagEl = buildEbmlElement(byteArrayOf(0x73, 0x73), stBytes)
        val tagsEl = buildEbmlElement(byteArrayOf(0x12, 0x54, 0xC3.toByte(), 0x67), tagEl)
        val out = ByteArrayOutputStream(bytes.size + tagsEl.size)
        out.write(bytes)
        out.write(tagsEl)
        return out.toByteArray()
    }

    private fun buildEbmlElement(id: ByteArray, payload: ByteArray): ByteArray {
        val vint = encodeEbmlVint(payload.size.toLong())
        val out = ByteArrayOutputStream(id.size + vint.size + payload.size)
        out.write(id)
        out.write(vint)
        out.write(payload)
        return out.toByteArray()
    }

    private fun encodeEbmlVint(value: Long): ByteArray {
        var width = 1
        while (width < 8 && value >= (1L shl (7 * width)) - 1L) width++
        val out = ByteArray(width)
        var v = value
        for (i in width - 1 downTo 0) {
            out[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        out[0] = (out[0].toInt() or (1 shl (8 - width))).toByte()
        return out
    }

    private fun readEbmlVint(bytes: ByteArray, offset: Int): Pair<Long, Int>? {
        if (offset >= bytes.size) return null
        val first = bytes[offset].toInt() and 0xFF
        if (first == 0) return null
        var width = 1
        var mask = 0x80
        while (first and mask == 0) {
            mask = mask shr 1
            width++
        }
        if (offset + width > bytes.size) return null
        var value = (first and mask.inv() and 0xFF).toLong()
        for (i in 1 until width) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value to width
    }

    // ── Ogg / Opus ─────────────────────────────────────────────────────────

    private fun tagOgg(bytes: ByteArray, metadata: AudioTagMetadata): ByteArray? {
        if (!bytes.startsWith(OGG_MAGIC)) return null
        // Locate page 0 (OpusHead) and page 1 (OpusTags) cleanly
        val page0Len = oggPageLength(bytes, 0) ?: return null
        if (page0Len >= bytes.size) return null
        val page1Len = oggPageLength(bytes, page0Len) ?: return null
        val page1SegmentCount = bytes[page0Len + 26].toInt() and 0xFF
        val page1HeaderLen = 27 + page1SegmentCount
        val page1Payload = bytes.copyOfRange(page0Len + page1HeaderLen, page0Len + page1Len)
        val opusHeader = "OpusTags".toByteArray(Charsets.US_ASCII)
        if (!page1Payload.startsWith(opusHeader)) return null

        val vorbisPayload = buildVorbisCommentPayloadForOgg(metadata)
        val fullPayload = opusHeader + vorbisPayload
        if (fullPayload.size > 254 * 255) {
            // Keep single Ogg page safe (omit large picture if over 64KB, keep text tags!)
            val textOnly = opusHeader + buildVorbisCommentPayload(metadata)
            if (textOnly.size > 254 * 255) return null
            return rebuildOggWithPage1(bytes, page0Len, page1Len, textOnly)
        }
        return rebuildOggWithPage1(bytes, page0Len, page1Len, fullPayload)
    }

    private fun buildVorbisCommentPayloadForOgg(metadata: AudioTagMetadata): ByteArray {
        val entries = mutableListOf<String>()
        cleanMeta(metadata.title)?.let { entries += "TITLE=$it" }
        cleanMeta(metadata.artist)?.let { entries += "ARTIST=$it" }
        cleanMeta(metadata.album)?.let { entries += "ALBUM=$it" }
        cleanMeta(metadata.genre)?.let { entries += "GENRE=$it" }
        cleanMeta(metadata.gratiaTrackId)?.let { entries += "$TRACK_ID_FIELD=$it" }
        metadata.lyricsPlainLrc?.takeIf { it.isNotBlank() }?.let { entries += "LYRICS=$it" }
        metadata.lyricsEnhancedLrc?.takeIf { it.isNotBlank() }?.let { entries += "$WORD_LYRICS_FIELD=$it" }
        metadata.coverArtworkBytes?.takeIf { it.isNotEmpty() }?.let { artBytes ->
            val picBlock = buildFlacPictureBlock(artBytes)
            val b64 = Base64.encodeToString(picBlock, Base64.NO_WRAP)
            entries += "METADATA_BLOCK_PICTURE=$b64"
        }
        val vendor = "Gratia".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        fun writeU32Le(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        writeU32Le(vendor.size)
        out.write(vendor)
        writeU32Le(entries.size)
        for (entry in entries) {
            val eBytes = entry.toByteArray(Charsets.UTF_8)
            writeU32Le(eBytes.size)
            out.write(eBytes)
        }
        return out.toByteArray()
    }

    private fun rebuildOggWithPage1(
        bytes: ByteArray,
        page0Len: Int,
        page1Len: Int,
        newPayload: ByteArray,
    ): ByteArray {
        val lacing = ByteArrayOutputStream()
        var rem = newPayload.size
        while (rem >= 255) {
            lacing.write(255)
            rem -= 255
        }
        lacing.write(rem)
        val lacingBytes = lacing.toByteArray()
        val page = ByteArray(27 + lacingBytes.size + newPayload.size)
        // Copy header prefix from old page1 (bytes 0..25), keeping serial & page sequence (1) & flags
        System.arraycopy(bytes, page0Len, page, 0, 26)
        // Zero CRC at bytes 22..25
        page[22] = 0; page[23] = 0; page[24] = 0; page[25] = 0
        page[26] = lacingBytes.size.toByte()
        System.arraycopy(lacingBytes, 0, page, 27, lacingBytes.size)
        System.arraycopy(newPayload, 0, page, 27 + lacingBytes.size, newPayload.size)
        val crc = oggCrc32(page)
        page[22] = (crc and 0xFF).toByte()
        page[23] = ((crc ushr 8) and 0xFF).toByte()
        page[24] = ((crc ushr 16) and 0xFF).toByte()
        page[25] = ((crc ushr 24) and 0xFF).toByte()

        val out = ByteArrayOutputStream(page0Len + page.size + (bytes.size - page0Len - page1Len))
        out.write(bytes, 0, page0Len)
        out.write(page)
        out.write(bytes, page0Len + page1Len, bytes.size - page0Len - page1Len)
        return out.toByteArray()
    }

    private fun readVorbisCommentFieldFromOgg(bytes: ByteArray, fieldName: String): String? {
        val page0Len = oggPageLength(bytes, 0) ?: return null
        val page1Len = oggPageLength(bytes, page0Len) ?: return null
        val segCount = bytes[page0Len + 26].toInt() and 0xFF
        val payloadStart = page0Len + 27 + segCount
        val payloadEnd = page0Len + page1Len
        val opusHeader = "OpusTags".toByteArray(Charsets.US_ASCII)
        if (!bytes.startsWithAt(opusHeader, payloadStart)) return null
        var p = payloadStart + opusHeader.size
        fun readLe(): Int? {
            if (p + 4 > payloadEnd) return null
            val v = (bytes[p].toInt() and 0xFF) or
                ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                ((bytes[p + 2].toInt() and 0xFF) shl 16) or
                ((bytes[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        val vendorLen = readLe() ?: return null
        p += vendorLen
        val count = readLe() ?: return null
        repeat(count.coerceAtMost(4_096)) {
            val len = readLe() ?: return null
            if (len < 0 || p + len > payloadEnd) return null
            val entry = String(bytes, p, len, Charsets.UTF_8)
            p += len
            if (entry.substringBefore('=').equals(fieldName, ignoreCase = true)) {
                return entry.substringAfter('=', "").trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun oggPageLength(bytes: ByteArray, offset: Int): Int? {
        if (offset + 27 > bytes.size) return null
        if (!bytes.startsWithAt(OGG_MAGIC, offset)) return null
        val segCount = bytes[offset + 26].toInt() and 0xFF
        if (offset + 27 + segCount > bytes.size) return null
        var bodyLen = 0
        for (i in 0 until segCount) {
            bodyLen += bytes[offset + 27 + i].toInt() and 0xFF
        }
        val total = 27 + segCount + bodyLen
        return if (offset + total <= bytes.size) total else null
    }

    private fun oggCrc32(page: ByteArray): Int {
        var crc = 0
        for (b in page) {
            crc = (crc shl 8) xor OGG_CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        }
        return crc
    }

    private val OGG_CRC_TABLE: IntArray = IntArray(256) { i ->
        var r = i shl 24
        repeat(8) {
            r = if ((r and Int.MIN_VALUE) != 0) (r shl 1) xor 0x04C11DB7 else r shl 1
        }
        r
    }

    // ── Byte helpers ───────────────────────────────────────────────────────

    private fun isMp4(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()

    private fun isMp3Frames(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xE0) == 0xE0

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = startsWithAt(prefix, 0)

    private fun ByteArray.startsWithAt(prefix: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + prefix.size > size) return false
        return prefix.indices.all { this[offset + it] == prefix[it] }
    }

    private fun List<ByteArray>.concat(): ByteArray {
        val total = sumOf { it.size }
        val out = ByteArray(total)
        var off = 0
        for (arr in this) {
            System.arraycopy(arr, 0, out, off, arr.size)
            off += arr.size
        }
        return out
    }

    private fun indexOfBytes(bytes: ByteArray, needle: ByteArray, from: Int, until: Int): Int? {
        if (needle.isEmpty()) return null
        val last = minOf(until, bytes.size) - needle.size
        var i = from.coerceAtLeast(0)
        outer@ while (i <= last) {
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) {
                    i++
                    continue@outer
                }
            }
            return i
        }
        return null
    }

    private fun readU32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    private fun readU64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        return v
    }

    private fun writeU32(b: ByteArray, off: Int, value: Long) {
        b[off] = ((value ushr 24) and 0xFF).toByte()
        b[off + 1] = ((value ushr 16) and 0xFF).toByte()
        b[off + 2] = ((value ushr 8) and 0xFF).toByte()
        b[off + 3] = (value and 0xFF).toByte()
    }

    private fun writeU64(b: ByteArray, off: Int, value: Long) {
        for (i in 0 until 8) {
            b[off + i] = ((value ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
    }
}
