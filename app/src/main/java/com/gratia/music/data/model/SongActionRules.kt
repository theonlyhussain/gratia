package com.gratia.music.data.model

enum class SongMembershipState {
    UNSAVED_ONLINE_STREAM,
    SAVED_ONLINE_SONG,
    DOWNLOADED_OFFLINE_SONG,
    LOCAL_LIBRARY_SONG,
}

data class SongMenuActionPolicy(
    val membership: SongMembershipState,
    val showAddToLibrary: Boolean,
    val showLibraryRemoval: Boolean,
    val libraryRemovalLabel: String?,
    val removalConfirmTitle: String,
    val removalConfirmBody: String,
    val removalDoneMessage: String,
)

object SongActionRules {

    fun classify(song: SongEntity, librarySongIds: Set<String>): SongMembershipState {
        if (song.isLocalTrack()) {
            return SongMembershipState.LOCAL_LIBRARY_SONG
        }
        if (song.isDownloaded) {
            return SongMembershipState.DOWNLOADED_OFFLINE_SONG
        }
        return if (song.id in librarySongIds || song.isFavorite) {
            SongMembershipState.SAVED_ONLINE_SONG
        } else {
            SongMembershipState.UNSAVED_ONLINE_STREAM
        }
    }

    fun menuPolicy(song: SongEntity, librarySongIds: Set<String>): SongMenuActionPolicy {
        return when (val membership = classify(song, librarySongIds)) {
            SongMembershipState.UNSAVED_ONLINE_STREAM -> SongMenuActionPolicy(
                membership = membership,
                showAddToLibrary = true,
                showLibraryRemoval = false,
                libraryRemovalLabel = null,
                removalConfirmTitle = "",
                removalConfirmBody = "",
                removalDoneMessage = "",
            )
            SongMembershipState.SAVED_ONLINE_SONG -> SongMenuActionPolicy(
                membership = membership,
                showAddToLibrary = false,
                showLibraryRemoval = true,
                libraryRemovalLabel = "Remove from Library",
                removalConfirmTitle = "Remove from Library",
                removalConfirmBody = "Remove '${song.title}' from your Gratia library?",
                removalDoneMessage = "Removed '${song.title}' from Library",
            )
            SongMembershipState.LOCAL_LIBRARY_SONG -> SongMenuActionPolicy(
                membership = membership,
                showAddToLibrary = false,
                showLibraryRemoval = true,
                libraryRemovalLabel = "Remove from Library",
                removalConfirmTitle = "Remove from Library",
                removalConfirmBody = "Remove '${song.title}' from your Gratia library? Your local audio file will not be deleted.",
                removalDoneMessage = "Removed '${song.title}' from Library",
            )
            SongMembershipState.DOWNLOADED_OFFLINE_SONG -> SongMenuActionPolicy(
                membership = membership,
                showAddToLibrary = false,
                showLibraryRemoval = true,
                libraryRemovalLabel = "Remove from Library",
                removalConfirmTitle = "Remove from Library",
                removalConfirmBody = "Remove '${song.title}' from your library? Use 'Remove download' to delete only the offline file.",
                removalDoneMessage = "Removed '${song.title}' from Library",
            )
        }
    }
}
