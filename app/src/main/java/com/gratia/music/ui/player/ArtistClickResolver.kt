package com.gratia.music.ui.player

import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.model.hasRemoteIdentity
import com.gratia.music.data.model.isLocalTrack
import com.gratia.music.utils.ArtistParser

/**
 * Resolves how tapping the artist label on the player or song rows should navigate.
 */
object ArtistClickResolver {

    sealed interface Outcome {
        data class OpenRemoteArtist(val channelId: String) : Outcome
        data class OpenLocalArtist(val artistName: String) : Outcome
        data class ResolveRemoteByName(val artistName: String, val allowLocalFallback: Boolean) : Outcome
        data class ShowMultiArtistPicker(val artists: List<String>) : Outcome
        data object NoOp : Outcome
    }

    fun parseCleanArtists(rawArtist: String?): List<String> =
        ArtistParser.parseArtists(rawArtist)

    fun parseCleanArtists(song: SongEntity): List<String> =
        ArtistParser.parseArtists(song)

    fun resolveInitialClick(song: SongEntity): Outcome {
        val parsed = parseCleanArtists(song)
        if (parsed.isEmpty()) {
            val id = song.providerArtistId?.takeIf { it.isNotBlank() }
            return if (song.hasRemoteIdentity() && id != null) {
                Outcome.OpenRemoteArtist(id)
            } else {
                Outcome.NoOp
            }
        }

        if (parsed.size > 1) {
            return Outcome.ShowMultiArtistPicker(parsed)
        }

        val singleName = parsed.first()
        if (!song.hasRemoteIdentity()) {
            return Outcome.OpenLocalArtist(singleName)
        }

        val remoteId = ArtistParser.resolveArtistId(song, singleName)
            ?: song.providerArtistId?.takeIf { it.isNotBlank() }
        if (remoteId != null) {
            return Outcome.OpenRemoteArtist(remoteId)
        }

        return Outcome.ResolveRemoteByName(
            artistName = singleName,
            allowLocalFallback = song.isLocalTrack() || song.isDownloaded,
        )
    }

    fun resolveFromPicker(song: SongEntity, selectedArtistName: String): Outcome {
        val cleanName = selectedArtistName.trim()
        if (cleanName.isBlank()) return Outcome.NoOp
        if (!song.hasRemoteIdentity()) {
            return Outcome.OpenLocalArtist(cleanName)
        }

        val remoteId = ArtistParser.resolveArtistId(song, cleanName)
        if (remoteId != null) {
            return Outcome.OpenRemoteArtist(remoteId)
        }

        return Outcome.ResolveRemoteByName(
            artistName = cleanName,
            allowLocalFallback = song.isLocalTrack() || song.isDownloaded,
        )
    }
}
