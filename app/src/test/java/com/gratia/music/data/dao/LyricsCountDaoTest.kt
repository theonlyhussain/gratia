package com.gratia.music.data.dao

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.model.LyricsEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30], application = Application::class)
class LyricsCountDaoTest {

    private lateinit var database: GratiaDatabase
    private lateinit var lyricsDao: LyricsDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GratiaDatabase::class.java,
        ).allowMainThreadQueries().build()
        lyricsDao = database.lyricsDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun `distinct song count ignores duplicate provider versions while version count sums all`() = runBlocking {
        lyricsDao.insertLyrics(
            LyricsEntity(songId = "song_1", text = "[00:01.00]Hello", isSynced = true, provider = "automatic"),
        )
        lyricsDao.insertLyrics(
            LyricsEntity(
                songId = "song_1",
                text = "[00:01.00]Hello edited",
                isSynced = true,
                provider = "manual",
                isManuallyEdited = true,
            ),
        )
        lyricsDao.insertLyrics(
            LyricsEntity(songId = "song_2", text = "Second track lyrics", isSynced = false, provider = "automatic"),
        )

        assertEquals(2, lyricsDao.getCachedLyricsSongCount().first())
        assertEquals(2, lyricsDao.getLyricsCount().first())
        assertEquals(3, lyricsDao.getLyricsVersionCount().first())
    }

    @Test
    fun `blank and whitespace-only lyric rows are excluded from counts`() = runBlocking {
        lyricsDao.insertLyrics(LyricsEntity(songId = "song_empty", text = "", isSynced = false, provider = "automatic"))
        lyricsDao.insertLyrics(LyricsEntity(songId = "song_spaces", text = "   \n  ", isSynced = false, provider = "manual"))
        lyricsDao.insertLyrics(LyricsEntity(songId = "song_real", text = "Real verse", isSynced = false, provider = "automatic"))

        assertEquals(1, lyricsDao.getCachedLyricsSongCount().first())
        assertEquals(1, lyricsDao.getLyricsVersionCount().first())
    }

    @Test
    fun `deleting or updating lyrics immediately updates reactive room counts`() = runBlocking {
        val autoEntry = LyricsEntity(songId = "song_edit", text = "Line 1", isSynced = false, provider = "automatic")
        lyricsDao.insertLyrics(autoEntry)
        assertEquals(1, lyricsDao.getCachedLyricsSongCount().first())

        lyricsDao.updateLyrics(autoEntry.copy(text = "  "))
        assertEquals(0, lyricsDao.getCachedLyricsSongCount().first())
        assertEquals(0, lyricsDao.getLyricsVersionCount().first())

        lyricsDao.updateLyrics(autoEntry.copy(text = "Restored line"))
        assertEquals(1, lyricsDao.getCachedLyricsSongCount().first())

        lyricsDao.deleteLyricsForSong("song_edit")
        assertEquals(0, lyricsDao.getCachedLyricsSongCount().first())
    }
}
