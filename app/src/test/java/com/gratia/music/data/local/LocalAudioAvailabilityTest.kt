package com.gratia.music.data.local

import com.gratia.music.data.model.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class LocalAudioAvailabilityTest {

    @Test
    fun `effective offline requires both network online and onlineDataEnabled`() {
        assertTrue(LocalAudioAvailability.isRemoteNetworkAllowed(isOnline = true, onlineDataEnabled = true))
        assertFalse(LocalAudioAvailability.isEffectiveOffline(isOnline = true, onlineDataEnabled = true))

        assertFalse(LocalAudioAvailability.isRemoteNetworkAllowed(isOnline = false, onlineDataEnabled = true))
        assertTrue(LocalAudioAvailability.isEffectiveOffline(isOnline = false, onlineDataEnabled = true))

        assertFalse(LocalAudioAvailability.isRemoteNetworkAllowed(isOnline = true, onlineDataEnabled = false))
        assertTrue(LocalAudioAvailability.isEffectiveOffline(isOnline = true, onlineDataEnabled = false))

        assertFalse(LocalAudioAvailability.isRemoteNetworkAllowed(isOnline = false, onlineDataEnabled = false))
        assertTrue(LocalAudioAvailability.isEffectiveOffline(isOnline = false, onlineDataEnabled = false))
    }

    @Test
    fun `streamed remote song with cached artwork is NOT playable offline`() {
        val streamedWithCachedArt = SongEntity(
            id = "ytm_abc123",
            title = "Streamed Song",
            artist = "Artist",
            storageProvider = "youtube_music",
            providerTrackId = "abc123",
            coverArtPath = "/data/user/0/cache/cover.jpg",
            isDownloaded = false,
            lastPlayedAt = System.currentTimeMillis(),
        )
        assertFalse(
            LocalAudioAvailability.isAudioPlayableOffline(
                song = streamedWithCachedArt,
                fileReadableAndNonEmpty = { true },
                uriReadable = { true },
            ),
        )
    }

    @Test
    fun `downloaded song requires verified readable non-empty file`() {
        val missingFile = SongEntity(
            id = "ytm_dl1",
            title = "Missing Download",
            artist = "Artist",
            storageProvider = "youtube_music",
            providerTrackId = "dl1",
            isDownloaded = true,
            downloadPath = "/data/downloads/missing.m4a",
        )
        assertFalse(
            LocalAudioAvailability.isAudioPlayableOffline(
                song = missingFile,
                fileReadableAndNonEmpty = { false },
                uriReadable = { false },
            ),
        )

        assertTrue(
            LocalAudioAvailability.isAudioPlayableOffline(
                song = missingFile,
                fileReadableAndNonEmpty = { it == "/data/downloads/missing.m4a" },
                uriReadable = { false },
            ),
        )
    }

    @Test
    fun `local song verifies real file path or content uri readability`() {
        val localSong = SongEntity(
            id = "loc_1",
            title = "Local Track",
            artist = "Local Artist",
            storageProvider = "local",
            storagePath = "/sdcard/Music/track.flac",
            localUri = "content://media/external/audio/media/42",
        )
        assertFalse(
            LocalAudioAvailability.isAudioPlayableOffline(
                song = localSong,
                fileReadableAndNonEmpty = { false },
                uriReadable = { false },
            ),
        )
        assertTrue(
            LocalAudioAvailability.isAudioPlayableOffline(
                song = localSong,
                fileReadableAndNonEmpty = { false },
                uriReadable = { it == "content://media/external/audio/media/42" },
            ),
        )
    }

    @Test
    fun `getCachedAudioStats counts only non-empty files in audio_cache`() {
        val tempRoot = createTempDirectory("gratia_cache_test").toFile()
        try {
            val audioDir = File(tempRoot, "audio_cache").apply { mkdirs() }
            File(audioDir, "empty.exo").createNewFile()
            File(audioDir, "track1.exo").writeBytes(ByteArray(128) { 1 })
            File(audioDir, "track2.exo").writeBytes(ByteArray(256) { 2 })

            val (count, bytes) = LocalAudioAvailability.getCachedAudioStats(tempRoot)
            assertEquals(2, count)
            assertEquals(384L, bytes)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
