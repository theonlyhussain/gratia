package com.gratia.music.data.scan

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gratia.music.data.CoverArtManager
import com.gratia.music.data.db.GratiaDatabase
import com.gratia.music.data.repository.SongRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Background worker that syncs missing cover art and genre data from Deezer.
 * Runs after every media scan to fill in gaps.
 */
class CoverArtSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Log.d("CoverArtSync", "Starting CoverArtSyncWorker")
            val db = GratiaDatabase.getInstance(applicationContext)
            val songRepo = SongRepository(db.songDao())

            // Fetch all songs to check for missing, broken, or non-custom low-res cover art AND missing genre.
            val allSongs = songRepo.getAllSongsOnce()
            val songsNeedingWork = allSongs.filter { song ->
                val isProtectedCustom = com.gratia.music.artwork.LocalArtworkProvider.isProtectedCustomSource(song.coverSource)
                val coverMissingOrWeak = !isProtectedCustom && run {
                    val path = song.coverArtPath
                    if (path.isNullOrBlank()) {
                        true
                    } else if (com.gratia.music.artwork.ArtworkUrlTransformer.isRemoteHttpUrl(path)) {
                        song.isDownloaded // Persist a real local cover for downloaded tracks
                    } else {
                        val dims = com.gratia.music.artwork.LocalArtworkProvider.readLocalDimensions(path)
                        dims == null || maxOf(dims.first, dims.second) < 400
                    }
                }
                coverMissingOrWeak || song.genre.isNullOrBlank()
            }

            if (songsNeedingWork.isEmpty()) {
                Log.d("CoverArtSync", "No songs need cover art or genre sync.")
                return@withContext Result.success()
            }

            var coverCount = 0
            var genreCount = 0

            for (song in songsNeedingWork) {
                if (isStopped) break

                val needsCover = !com.gratia.music.artwork.LocalArtworkProvider.isProtectedCustomSource(song.coverSource) && run {
                    val path = song.coverArtPath
                    if (path.isNullOrBlank()) {
                        true
                    } else if (com.gratia.music.artwork.ArtworkUrlTransformer.isRemoteHttpUrl(path)) {
                        song.isDownloaded
                    } else {
                        val dims = com.gratia.music.artwork.LocalArtworkProvider.readLocalDimensions(path)
                        dims == null || maxOf(dims.first, dims.second) < 400
                    }
                }

                // Prefer archival URLs the song already carries (upgraded to 1200/2400) before Deezer lookup.
                var resolvedCandidates = if (needsCover) {
                    com.gratia.music.artwork.ArtworkCacheManager.archivalDownloadUrlsForSong(song)
                } else {
                    emptyList()
                }
                val result = if (resolvedCandidates.isEmpty() || song.genre.isNullOrBlank()) {
                    CoverArtFetcher.searchDeezer(
                        artist = song.artist,
                        title = song.title,
                        album = song.album,
                        isrc = song.isrc,
                        durationMs = song.durationMs.takeIf { it > 0L },
                        includeGenre = song.genre.isNullOrBlank(),
                    )
                } else {
                    null
                }
                if (result?.coverUrl != null) {
                    resolvedCandidates = (resolvedCandidates + result.coverUrl).distinct()
                }

                if (needsCover && resolvedCandidates.isNotEmpty()) {
                    val saved = com.gratia.music.artwork.ArtworkResolver.default.cacheManager
                        .downloadHighestCandidate(
                            coversDir = com.gratia.music.artwork.ArtworkCacheManager.coversDirectory(applicationContext),
                            keyPrefix = song.id,
                            candidateUrls = resolvedCandidates,
                        )
                    if (saved != null &&
                        com.gratia.music.artwork.LocalArtworkProvider.shouldReplaceExisting(
                            existingPath = song.coverArtPath,
                            existingSource = song.coverSource,
                            newWidth = saved.width,
                            newHeight = saved.height,
                        )
                    ) {
                        val source = if (result?.coverUrl == resolvedCandidates.firstOrNull()) "deezer" else (song.coverSource ?: "youtube_music_highres")
                        songRepo.updateCoverArt(song.id, saved.file.absolutePath, source)
                        coverCount++
                    }
                }

                // Save genre if missing
                if (song.genre.isNullOrBlank() && !result?.genre.isNullOrBlank()) {
                    songRepo.updateGenre(song.id, result!!.genre!!)
                    genreCount++
                }

                // Throttle to avoid rate limits
                delay(400)
            }

            Log.d("CoverArtSync", "Finished syncing. Covers: $coverCount, Genres: $genreCount")
            Result.success()
        } catch (e: Exception) {
            Log.e("CoverArtSync", "Error syncing", e)
            Result.failure()
        }
    }

    private fun downloadBitmap(urlString: String): android.graphics.Bitmap? {
        return try {
            val url = URL(urlString)
            val connection = url.openConnection() as HttpURLConnection
            connection.doInput = true
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.connect()
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                val input = connection.inputStream
                BitmapFactory.decodeStream(input)
            } else null
        } catch (e: Exception) {
            Log.e("CoverArtSync", "Failed to download image", e)
            null
        }
    }
}
