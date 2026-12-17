package com.gratia.music.utils

import com.gratia.music.data.model.SongEntity
import com.gratia.music.provider.MusicProviderType
import com.gratia.music.provider.RemoteArtistRef
import com.gratia.music.provider.RemoteTrack
import com.gratia.music.provider.RemoteTrackMapper
import com.gratia.music.ui.player.ArtistClickResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistParserTest {

    @Test
    fun `natural band names with and, ampersand, comma, plus stay intact as a single artist`() {
        assertEquals(listOf("She and Him"), ArtistParser.parseArtists("She and Him"))
        assertEquals(listOf("Simon & Garfunkel"), ArtistParser.parseArtists("Simon & Garfunkel"))
        assertEquals(listOf("Earth, Wind & Fire"), ArtistParser.parseArtists("Earth, Wind & Fire"))
        assertEquals(listOf("Tyler, The Creator"), ArtistParser.parseArtists("Tyler, The Creator"))
        assertEquals(listOf("Florence + The Machine"), ArtistParser.parseArtists("Florence + The Machine"))
        assertEquals(listOf("Ft. Worth Band"), ArtistParser.parseArtists("Ft. Worth Band"))
    }

    @Test
    fun `explicit featuring markers separate credited artists without altering single band names`() {
        assertEquals(
            listOf("Artist A", "Artist B"),
            ArtistParser.parseArtists("Artist A feat. Artist B"),
        )
        assertEquals(
            listOf("Artist A", "Artist B"),
            ArtistParser.parseArtists("Artist A ft. Artist B"),
        )
        assertEquals(
            listOf("Artist A", "Artist B"),
            ArtistParser.parseArtists("Artist A (feat. Artist B)"),
        )
        assertEquals(
            listOf("Simon & Garfunkel", "Earth, Wind & Fire"),
            ArtistParser.parseArtists("Simon & Garfunkel feat. Earth, Wind & Fire"),
        )
        assertEquals(
            listOf("She and Him", "Florence + The Machine"),
            ArtistParser.parseArtists("She and Him [featuring Florence + The Machine]"),
        )
    }

    @Test
    fun `structured artist list preserves individual artists, deduplicates case-insensitively, and collapses whitespace`() {
        val structured = ArtistParser.parseArtists(
            structuredArtists = listOf("  Artist A  ", "Artist B", "artist a", "  "),
            rawArtistString = "Ignored Display String",
        )
        assertEquals(listOf("Artist A", "Artist B"), structured)

        val bandsInStructured = ArtistParser.parseArtists(
            structuredArtists = listOf("Earth, Wind & Fire", "Tyler, The Creator"),
            rawArtistString = "Earth, Wind & Fire, Tyler, The Creator",
        )
        assertEquals(listOf("Earth, Wind & Fire", "Tyler, The Creator"), bandsInStructured)

        assertEquals(
            listOf("She and Him"),
            ArtistParser.parseArtists("  She   and   Him  "),
        )
        assertTrue(ArtistParser.parseArtists("").isEmpty())
        assertTrue(ArtistParser.parseArtists(null as String?).isEmpty())
        assertTrue(ArtistParser.parseArtists("<unknown>").isEmpty())
        assertTrue(ArtistParser.parseArtists("Unknown Artist").isEmpty())
    }

    @Test
    fun `artistsMatch uses normalized exact identity instead of substring matching`() {
        val song = SongEntity(
            id = "s1",
            title = "Why",
            artist = "She and Him",
        )
        assertTrue(ArtistParser.artistsMatch(song, "She and Him"))
        assertTrue(ArtistParser.artistsMatch(song, "she  and  him"))
        assertFalse(ArtistParser.artistsMatch(song, "She"))
        assertFalse(ArtistParser.artistsMatch(song, "Him"))
        assertFalse(ArtistParser.artistsMatch("Queensrÿche", "Queen"))
    }

    @Test
    fun `RemoteTrackMapper preserves structured credits and IDs while keeping display credit intact`() {
        val remote = RemoteTrack(
            id = "vid1",
            provider = MusicProviderType.YOUTUBE_MUSIC,
            title = "Collab",
            artists = listOf(
                RemoteArtistRef(id = "UC_1", name = "Earth, Wind & Fire"),
                RemoteArtistRef(id = "UC_2", name = "She and Him"),
            ),
            videoId = "vid1",
        )

        val entity = RemoteTrackMapper.toSongEntity(remote)
        // Display string untouched
        assertEquals("Earth, Wind & Fire, She and Him", entity.artist)
        // Structured artists preserved cleanly in navigation/grouping
        assertEquals(
            listOf("Earth, Wind & Fire", "She and Him"),
            ArtistParser.parseArtists(entity),
        )
        assertEquals("UC_1", ArtistParser.resolveArtistId(entity, "Earth, Wind & Fire"))
        assertEquals("UC_2", ArtistParser.resolveArtistId(entity, "She and Him"))

        val click = ArtistClickResolver.resolveInitialClick(entity)
        assertTrue(click is ArtistClickResolver.Outcome.ShowMultiArtistPicker)
        assertEquals(
            ArtistClickResolver.Outcome.OpenRemoteArtist("UC_2"),
            ArtistClickResolver.resolveFromPicker(entity, "She and Him"),
        )
    }
}
