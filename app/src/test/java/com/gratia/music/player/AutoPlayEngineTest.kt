package com.gratia.music.player

import com.gratia.music.data.model.SongEntity
import com.gratia.music.provider.MusicProviderType
import com.gratia.music.provider.RemoteAlbumRef
import com.gratia.music.provider.RemoteArtistRef
import com.gratia.music.provider.RemoteTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class AutoPlayEngineTest {

    private fun remote(
        videoId: String,
        title: String,
        artist: String = "Artist",
        album: String? = null,
        durationSec: Int? = null,
    ) = RemoteTrack(
        id = "ytm_$videoId",
        provider = MusicProviderType.YOUTUBE_MUSIC,
        title = title,
        artists = listOf(RemoteArtistRef(id = "art_$videoId", name = artist)),
        album = album?.let { RemoteAlbumRef(id = "alb_$videoId", name = it) },
        durationMs = durationSec?.times(1000L),
        durationText = durationSec?.let { "%d:%02d".format(it / 60, it % 60) },
        artworkUrl = "https://lh3.googleusercontent.com/$videoId=w544-h544",
        videoId = videoId,
    )

    @Test
    fun `local track matches best online recording by artist album and duration then fetches radio`() = runBlocking {
        val localSong = SongEntity(
            id = "local-uuid-1",
            title = "Numb",
            artist = "Linkin Park",
            album = "Meteora",
            durationMs = 185_000L,
            storageProvider = "local",
            localUri = "content://media/external/audio/media/42",
        )
        val searchQueries = mutableListOf<String>()
        val requestedSeeds = mutableListOf<String>()

        val engine = AutoPlayEngine(
            searchOnlineTracks = { query, _ ->
                searchQueries += query
                listOf(
                    // Decoy live / wrong artist first in search results
                    remote("wrong_cover", "Numb (Acoustic Cover)", "Other Singer", durationSec = 185),
                    remote("wrong_duration", "Numb", "Linkin Park", durationSec = 420),
                    remote("match_numb", "Numb", "Linkin Park", album = "Meteora", durationSec = 186),
                )
            },
            fetchRelatedTracks = { vid ->
                requestedSeeds += vid
                listOf(
                    // Self-duplicate returned by YT Music watch queue must be stripped
                    remote("match_numb", "Numb", "Linkin Park", durationSec = 186),
                    // Duplicate title+artist with different videoId must also be stripped
                    remote("dup_numb", "Numb", "Linkin Park", durationSec = 185),
                    remote("in_the_end", "In The End", "Linkin Park", durationSec = 216),
                    remote("faint", "Faint", "Linkin Park", durationSec = 162),
                )
            },
            isEffectiveOfflineProvider = { false },
        )

        val firstOutcome = engine.suggestionsForTrack(localSong, knownIds = setOf(localSong.id))
        assertTrue(firstOutcome is RadioOutcome.Tracks)
        val suggestions = (firstOutcome as RadioOutcome.Tracks).suggestions
        assertEquals(listOf("match_numb"), requestedSeeds)
        assertEquals(listOf("in_the_end", "faint"), suggestions.map { it.providerTrackId })

        // Re-requesting for the same local song reuses cached seed without re-searching
        val secondOutcome = engine.suggestionsForTrack(
            localSong,
            knownIds = setOf(localSong.id, "ytm_in_the_end"),
        )
        assertEquals(1, searchQueries.size)
        assertEquals(listOf("faint"), (secondOutcome as RadioOutcome.Tracks).suggestions.map { it.providerTrackId })
    }

    @Test
    fun `unknown artist placeholder is stripped from seed search and enforces strict duration check`() = runBlocking {
        val localUnknownArtist = SongEntity(
            id = "local-uuid-2",
            title = "Dreams",
            artist = "Unknown Artist",
            durationMs = 255_000L,
            storageProvider = "local",
            localUri = "content://media/external/audio/media/99",
        )
        val queries = mutableListOf<String>()

        val engine = AutoPlayEngine(
            searchOnlineTracks = { query, _ ->
                queries += query
                listOf(
                    remote("bad_dur", "Dreams", "Some Band", durationSec = 180), // 75s drift -> rejected
                    remote("good_match", "Dreams", "The Cranberries", durationSec = 271), // 16s drift (>12s when artistless)
                    remote("exact_match", "Dreams", "Fleetwood Mac", durationSec = 254), // 1s drift -> accepted
                )
            },
            fetchRelatedTracks = { vid ->
                listOf(remote("next_$vid", "Everywhere", "Fleetwood Mac", durationSec = 228))
            },
            isEffectiveOfflineProvider = { false },
        )

        val outcome = engine.suggestionsForTrack(localUnknownArtist, knownIds = setOf(localUnknownArtist.id))
        assertEquals(listOf("dreams"), queries)
        val suggestions = (outcome as RadioOutcome.Tracks).suggestions
        assertEquals(listOf("next_exact_match"), suggestions.map { it.providerTrackId })
    }

    @Test
    fun `offline or network failure returns Failed and never falls back to random local tracks`() = runBlocking {
        val localSong = SongEntity(
            id = "local-uuid-3",
            title = "Time",
            artist = "Pink Floyd",
            durationMs = 413_000L,
            storageProvider = "local",
        )

        val offlineEngine = AutoPlayEngine(
            searchOnlineTracks = { _, _ -> error("Should not hit network when offline") },
            fetchRelatedTracks = { _ -> error("Should not hit network when offline") },
            isEffectiveOfflineProvider = { true },
        )
        assertEquals(RadioOutcome.Failed, offlineEngine.suggestionsForTrack(localSong, emptySet()))

        val errorEngine = AutoPlayEngine(
            searchOnlineTracks = { _, _ -> throw IOException("timeout") },
            fetchRelatedTracks = { _ -> emptyList() },
            isEffectiveOfflineProvider = { false },
        )
        assertEquals(RadioOutcome.Failed, errorEngine.suggestionsForTrack(localSong, emptySet()))
    }

    @Test
    fun `unmatched local track returns honest empty list instead of random local suggestions`() = runBlocking {
        val obscureLocal = SongEntity(
            id = "local-uuid-4",
            title = "Voice Memo 004",
            artist = "Hussain",
            durationMs = 45_000L,
            storageProvider = "local",
        )
        val radioCalls = AtomicInteger(0)

        val engine = AutoPlayEngine(
            searchOnlineTracks = { _, _ ->
                listOf(remote("unrelated", "Bohemian Rhapsody", "Queen", durationSec = 354))
            },
            fetchRelatedTracks = {
                radioCalls.incrementAndGet()
                listOf(remote("never", "Never", "Artist"))
            },
            isEffectiveOfflineProvider = { false },
        )

        val outcome = engine.suggestionsForTrack(obscureLocal, emptySet())
        assertEquals(RadioOutcome.Tracks(emptyList()), outcome)
        assertEquals(0, radioCalls.get())
    }
}
