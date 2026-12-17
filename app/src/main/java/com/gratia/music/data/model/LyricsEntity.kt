package com.gratia.music.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Entity representing local lyrics storage.
 * Separated from SongEntity to allow independent updates, manual overrides,
 * and different providers (e.g. automatic 10-provider pipeline, manual edit).
 */
@Entity(tableName = "lyrics", primaryKeys = ["songId", "provider"])
data class LyricsEntity(
    val songId: String,
    val text: String,
    val isSynced: Boolean,
    val provider: String, // slot: "automatic" (provider-chosen) or "manual"
    /**
     * The provider that actually produced the chosen result — "lrc.red",
     * "BiniLyrics", "BetterLyrics", "LRCLIB", … Kept apart from [provider] because
     * the slot answers "is this the auto pick or the user's edit?" while this answers
     * "who gets the credit?".
     */
    val providerName: String? = null,
    val offsetMs: Long = 0L,
    val isManuallyEdited: Boolean = false,
    val downloadDate: Long = System.currentTimeMillis(),
    val hash: String = "", // Optional hash for future validation
    val isWordLevel: Boolean = false,
    val isActiveOverride: Boolean = false,
    val sourceId: String? = null,
    val timingType: String? = null,
    val matchedTitle: String? = null,
    val matchedArtist: String? = null,
    val matchedDurationMs: Long? = null,
    val matchedIsrc: String? = null,
    val matchedVideoId: String? = null,
    @ColumnInfo(defaultValue = "0")
    val pipelineVersion: Int = 0
) {
    companion object {
        const val CURRENT_PIPELINE_VERSION = 2
    }
}
