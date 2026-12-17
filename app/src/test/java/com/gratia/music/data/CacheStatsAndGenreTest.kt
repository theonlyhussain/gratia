package com.gratia.music.data

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.request.ImageRequest
import com.gratia.music.artwork.ArtworkQuality
import com.gratia.music.artwork.ArtworkResolutionInterceptor
import com.gratia.music.artwork.ArtworkUrlTransformer
import com.gratia.music.data.dao.ListeningEventTimeSlice
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.metadata.GenreNormalizer
import com.gratia.music.data.model.CachedAudioEntity
import com.gratia.music.data.model.ListeningEventEntity
import com.gratia.music.data.model.LyricsEntity
import com.gratia.music.data.model.PlaybackHistoryEntity
import com.gratia.music.data.model.PlaylistEntity
import com.gratia.music.data.model.PlaylistSongCrossRef
import com.gratia.music.data.model.SongEntity
import com.gratia.music.data.repository.StatsRepository
import com.gratia.music.player.PlaybackCachePolicy
import com.gratia.music.testutil.LoopbackHttpServer
import com.gratia.music.testutil.LoopbackResponse
import com.gratia.music.utils.TextSanitizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class CacheStatsAndGenreTest {

    private fun <T> runWithMainLooperPumped(block: suspend () -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val result = CompletableDeferred<Result<T>>()
        scope.launch {
            result.complete(runCatching { withTimeout(15_000L) { block() } })
        }
        val deadline = System.currentTimeMillis() + 20_000L
        while (!result.isCompleted && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        scope.cancel()
        check(result.isCompleted) { "Timed out waiting for Coil execution" }
        return runBlocking { result.await().getOrThrow() }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: GratiaDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(
            context,
            GratiaDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun `genre normalizer splits multi-genre tags, resolves ID3 codes, and collapses casing duplicates`() {
        assertEquals(
            listOf("Indie", "Alternative Rock", "Electronic"),
            GenreNormalizer.parseGenres("indie; Alternative Rock / electronic "),
        )
        assertEquals(listOf("Rock"), GenreNormalizer.parseGenres("(17)"))
        assertEquals(listOf("R&B", "Hip-Hop"), GenreNormalizer.parseGenres("r&b, hip hop"))
        assertTrue(GenreNormalizer.parseGenres("<unknown>").isEmpty())

        val songs = listOf(
            SongEntity(id = "s1", title = "A", artist = "X", genre = "rock"),
            SongEntity(id = "s2", title = "B", artist = "Y", genre = "  Rock; Indie "),
            SongEntity(id = "s3", title = "C", artist = "Z", genre = "ROCK"),
            SongEntity(id = "s4", title = "D", artist = "W", genre = null),
        )
        val grouped = GenreNormalizer.groupSongsByGenre(songs)
        assertEquals(listOf("Rock", "Indie"), grouped.map { it.first })
        assertEquals(3, grouped.first().second.size)
        assertEquals(listOf("s1", "s2", "s3"), GenreNormalizer.songsMatchingGenre(songs, "rock").map { it.id })
    }

    @Test
    fun `playback cache policy distinguishes partial streams, enforces 15-day retention and LRU, and protects active key`() {
        assertFalse(PlaybackCachePolicy.isStreamComplete(cachedBytes = 100_000L, contentLength = 200_000L))
        assertFalse(PlaybackCachePolicy.isStreamComplete(cachedBytes = 100_000L, contentLength = -1L))
        assertTrue(PlaybackCachePolicy.isStreamComplete(cachedBytes = 200_000L, contentLength = 200_000L))

        val now = 1_760_000_000_000L
        val dayMs = 24L * 60L * 60L * 1000L
        val staleEntry = CachedAudioEntity(
            songId = "old",
            cacheKey = "audio_old",
            title = "Old",
            artist = "A",
            cachedBytes = 5_000_000L,
            contentLength = 5_000_000L,
            isComplete = true,
            lastAccessedAt = now - (16L * dayMs),
        )
        val recentOldest = CachedAudioEntity(
            songId = "lru_1",
            cacheKey = "audio_lru_1",
            title = "LRU 1",
            artist = "A",
            cachedBytes = 4_000_000L,
            contentLength = 4_000_000L,
            isComplete = true,
            lastAccessedAt = now - (10L * dayMs),
        )
        val activeStale = CachedAudioEntity(
            songId = "active",
            cacheKey = "audio_active",
            title = "Playing",
            artist = "A",
            cachedBytes = 5_000_000L,
            contentLength = 5_000_000L,
            isComplete = true,
            lastAccessedAt = now - (20L * dayMs),
        )
        val newest = CachedAudioEntity(
            songId = "fresh",
            cacheKey = "audio_fresh",
            title = "Fresh",
            artist = "A",
            cachedBytes = 4_000_000L,
            contentLength = 4_000_000L,
            isComplete = true,
            lastAccessedAt = now - (1L * dayMs),
        )

        val evictions = PlaybackCachePolicy.selectEvictions(
            entries = listOf(staleEntry, recentOldest, activeStale, newest),
            maxTotalBytes = 10_000_000L,
            nowMs = now,
            activeCacheKey = "audio_active",
        )
        // staleEntry expired (>15d), activeStale is protected, recentOldest evicted for 10MB budget (5M + 4M <= 10M once recentOldest is dropped).
        assertEquals(setOf("old", "lru_1"), evictions.map { it.songId }.toSet())
        assertFalse(evictions.any { it.songId == "active" })
    }

    @Test
    fun `clearListeningHistoryTransaction removes history and stats while keeping songs, downloads, cache, playlists, favorites, and lyrics intact`() = runBlocking {
        val songDao = database.songDao()
        val playlistDao = database.playlistDao()
        val lyricsDao = database.lyricsDao()
        val eventDao = database.listeningEventDao()
        val historyDao = database.playbackHistoryDao()
        val cachedAudioDao = database.cachedAudioDao()

        val dlSong = SongEntity(
            id = "ytm_dl1",
            title = "Downloaded Song",
            artist = "Artist A",
            isFavorite = true,
            isDownloaded = true,
            downloadPath = "/data/user/0/dl1.m4a",
            storageProvider = "youtube_music",
            providerTrackId = "dl1",
            playCount = 4,
            totalListenTime = 360_000L,
        )
        songDao.insertSong(dlSong)

        val playlist = PlaylistEntity(id = "pl1", name = "My List")
        playlistDao.insertPlaylist(playlist)
        playlistDao.addSongToPlaylist(PlaylistSongCrossRef(playlistId = "pl1", songId = dlSong.id))
        lyricsDao.insertLyrics(LyricsEntity(songId = dlSong.id, text = "Real lyrics", isSynced = false, provider = "automatic"))
        cachedAudioDao.upsert(
            CachedAudioEntity(
                songId = "ytm_cached",
                cacheKey = "audio_ytm_cached",
                title = "Cached Track",
                artist = "Artist B",
                cachedBytes = 3_000_000L,
                contentLength = 3_000_000L,
                isComplete = true,
            )
        )
        eventDao.insertEvent(
            ListeningEventEntity(
                songId = dlSong.id,
                eventType = "complete",
                listenedSeconds = 180L,
                completed = true,
                qualifiedPlay = true,
                title = dlSong.title,
                artist = dlSong.artist,
            )
        )
        historyDao.insert(
            PlaybackHistoryEntity(
                songId = dlSong.id,
                title = dlSong.title,
                artist = dlSong.artist,
                source = "DOWNLOADED_REMOTE",
            )
        )

        assertEquals(1L, eventDao.getCompletedPlayCount(0L, Long.MAX_VALUE))

        database.clearListeningHistoryTransaction()

        assertEquals(0L, eventDao.getCompletedPlayCount(0L, Long.MAX_VALUE))
        assertEquals(0L, eventDao.getTotalListeningSeconds(0L, Long.MAX_VALUE) ?: 0L)
        assertTrue(historyDao.recent(10).first().isEmpty())

        // All durable user assets remain untouched:
        val restoredSong = songDao.getSongById(dlSong.id)!!
        assertTrue(restoredSong.isFavorite)
        assertTrue(restoredSong.isDownloaded)
        assertEquals(0, restoredSong.playCount)
        assertEquals(0L, restoredSong.totalListenTime)
        assertEquals(1, playlistDao.getAllPlaylists().first().size)
        assertEquals(1, playlistDao.getSongsForPlaylist("pl1").first().size)
        assertEquals(1, lyricsDao.getCachedLyricsSongCount().first())
        assertEquals(1, cachedAudioDao.getAllOnce().size)
    }

    @Test
    fun `stats activity bucketing aggregates real events in local timezone without fabricating gaps`() {
        val zone = ZoneId.of("America/New_York")
        val now = ZonedDateTime.of(2026, 5, 14, 15, 30, 0, 0, zone) // Thursday May 14
        val monMorning = ZonedDateTime.of(2026, 5, 11, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        val thuAfternoon = ZonedDateTime.of(2026, 5, 14, 14, 0, 0, 0, zone).toInstant().toEpochMilli()

        val slices = listOf(
            ListeningEventTimeSlice(monMorning, listenedSeconds = 180L, qualifiedPlay = true, completed = true),
            ListeningEventTimeSlice(thuAfternoon, listenedSeconds = 240L, qualifiedPlay = true, completed = false),
        )

        val weekBuckets = StatsRepository.aggregateActivity(slices, StatsRepository.ActivityPeriod.WEEK, now)
        assertEquals(7, weekBuckets.size)
        assertEquals(180L, weekBuckets[0].listenedSeconds) // Monday
        assertEquals(0L, weekBuckets[1].listenedSeconds)   // Tuesday: never interpolated
        assertEquals(240L, weekBuckets[3].listenedSeconds) // Thursday
        assertEquals(1L, weekBuckets[0].plays)
        assertEquals(1L, weekBuckets[3].plays)

        val (start, end) = StatsRepository.boundsFor(StatsRepository.ActivityPeriod.TODAY, now)
        assertEquals(ZonedDateTime.of(2026, 5, 14, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), start)
        assertEquals(ZonedDateTime.of(2026, 5, 15, 0, 0, 0, 0, zone).toInstant().toEpochMilli() - 1L, end)
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun `explore canonical keys strip volatile params and disk cache plus failure cooldown prevent repeated downloads`() {
        val urlA = "https://i9.ytimg.com/pl_c/abc123/default.jpg?sqp=-oaymwEXCJADEOABSFQq&rs=AOn4CLOne"
        val urlB = "https://i9.ytimg.com/pl_c/abc123/default.jpg?sqp=-oaymwEXDIFFERENT&rs=AOn4CLTwo"
        assertEquals(
            ArtworkUrlTransformer.bucketCacheKey(urlA, ArtworkQuality.MEDIUM.maxPx),
            ArtworkUrlTransformer.bucketCacheKey(urlB, ArtworkQuality.MEDIUM.maxPx),
        )

        val pngBytes = ByteArrayOutputStream().apply {
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, this)
            bmp.recycle()
        }.toByteArray()

        val hitCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)
        val server = LoopbackHttpServer().apply {
            route("/cover/cat.png") {
                hitCount.incrementAndGet()
                LoopbackResponse(
                    status = 200,
                    body = pngBytes,
                    headers = mapOf("Content-Type" to "image/png"),
                )
            }
            route("/cover/broken.png") {
                failCount.incrementAndGet()
                LoopbackResponse(status = 503)
            }
        }.start()

        try {
            val diskDir = tempFolder.newFolder("coil_explore_disk")
            var currentNow = 10_000L
            lateinit var loader: ImageLoader
            loader = ImageLoader.Builder(context)
                .respectCacheHeaders(false)
                .diskCache {
                    DiskCache.Builder().directory(diskDir).maxSizeBytes(10L * 1024 * 1024).build()
                }
                .components {
                    add(
                        ArtworkResolutionInterceptor(
                            imageLoaderProvider = { loader },
                            isOnlineProvider = { true },
                            clockMsProvider = { currentNow },
                            failureCooldownMs = 60_000L,
                        )
                    )
                }
                .build()

            val imgUrl1 = server.url("/cover/cat.png?sqp=111&rs=AAA")
            val imgUrl2 = server.url("/cover/cat.png?sqp=222&rs=BBB")
            val key = ArtworkUrlTransformer.bucketCacheKey(imgUrl1, ArtworkQuality.MEDIUM.maxPx)!!

            try {
                runWithMainLooperPumped {
                    loader.execute(
                        ImageRequest.Builder(context)
                            .data(imgUrl1)
                            .size(ArtworkQuality.MEDIUM.maxPx)
                            .allowHardware(false)
                            .diskCacheKey(key)
                            .memoryCacheKey(key)
                            .build()
                    )
                    // Clear memory cache cleanly to simulate revisiting Explore across app relaunches:
                    // disk cache MUST satisfy the second load with zero network requests!
                    loader.memoryCache?.clear()
                    loader.execute(
                        ImageRequest.Builder(context)
                            .data(imgUrl2)
                            .size(ArtworkQuality.MEDIUM.maxPx)
                            .allowHardware(false)
                            .diskCacheKey(key)
                            .memoryCacheKey(key)
                            .build()
                    )
                    assertEquals(1, hitCount.get())

                    val brokenUrl = server.url("/cover/broken.png")
                    val brokenKey = ArtworkUrlTransformer.bucketCacheKey(brokenUrl, ArtworkQuality.MEDIUM.maxPx)!!
                    repeat(3) {
                        loader.execute(
                            ImageRequest.Builder(context)
                                .data(brokenUrl)
                                .size(ArtworkQuality.MEDIUM.maxPx)
                                .allowHardware(false)
                                .diskCacheKey(brokenKey)
                                .build()
                        )
                    }
                    assertEquals("Failure backoff should prevent infinite retry loop while in cooldown", 1, failCount.get())
                }
            } finally {
                loader.shutdown()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `seasonal heading emoji stripper removes emojis while keeping text clean`() {
        assertEquals("Cozy Season", TextSanitizer.stripEmojis("Cozy Season \uD83C\uDF42"))
        assertEquals("Warm & Cozy", TextSanitizer.stripEmojis("Warm & Cozy ☕✨"))
        assertEquals("Winter Chill", TextSanitizer.stripEmojis("❄️ Winter Chill ☃️"))
        assertEquals("Today's Top Hits", TextSanitizer.stripEmojis("Today's Top Hits"))
    }
}
