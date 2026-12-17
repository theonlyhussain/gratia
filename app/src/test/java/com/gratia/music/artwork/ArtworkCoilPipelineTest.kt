/*
 * Copyright (C) 2026 Gratia Music
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.gratia.music.artwork

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoilApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class ArtworkCoilPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Runs suspend Coil work off Robolectric's Main Looper while pumping the main looper
     * so `Dispatchers.Main.immediate` inside Coil `ImageLoader.execute` never deadlocks.
     */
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

    private fun pngBytes(width: Int, height: Int, color: Int = 0xFFAA2233.toInt()): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun buildTestLoader(
        onlineState: AtomicBoolean,
        httpHandler: (String) -> Pair<Int, ByteArray?>,
    ): ImageLoader {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cacheDir = tempFolder.newFolder("coil_${System.nanoTime()}")
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (code, bytes) = httpHandler(url)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body((bytes ?: ByteArray(0)).toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        lateinit var loader: ImageLoader
        loader = ImageLoader.Builder(context)
            .okHttpClient { client }
            .respectCacheHeaders(false)
            .memoryCache { MemoryCache.Builder(context).maxSizeBytes(16 * 1024 * 1024).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir).maxSizeBytes(32 * 1024 * 1024).build() }
            .components {
                add(
                    ArtworkResolutionInterceptor(
                        imageLoaderProvider = { loader },
                        isOnlineProvider = { onlineState.get() },
                    )
                )
            }
            .build()
        return loader
    }

    @Test
    fun thumbnailFetchDoesNotPoisonExpandedPlayerAndHigherBucketReusesOffline() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val online = AtomicBoolean(true)
        val networkCalls = mutableListOf<String>()

        val loader = buildTestLoader(online) { url ->
            networkCalls += url
            when {
                url.contains("w1200-h1200") -> 200 to pngBytes(1200, 1200)
                url.contains("w256-h256") -> 200 to pngBytes(256, 256)
                else -> 404 to null
            }
        }

        try {
            // Warm Robolectric native Skia graphics outside the 15s Coil execution budget.
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).recycle()
            runWithMainLooperPumped {
                val searchThumb = "https://lh3.googleusercontent.com/testcover=w120-h120-l90-rj"

                // 1. Search row requests small 256 bucket
                val rowRes = loader.execute(
                    ImageRequest.Builder(context)
                        .data(searchThumb)
                        .size(256)
                        .allowHardware(false)
                        .build()
                ) as SuccessResult
                assertEquals(256, (rowRes.drawable as BitmapDrawable).bitmap.width)

                // 2. Expanded player requests 1200 bucket — must NOT be poisoned by cached 256px!
                val playerRes = loader.execute(
                    ImageRequest.Builder(context)
                        .data(searchThumb)
                        .size(1200)
                        .allowHardware(false)
                        .build()
                ) as SuccessResult
                assertEquals(1200, (playerRes.drawable as BitmapDrawable).bitmap.width)

                // 3. Offline reuse: smaller row/MiniPlayer hits cached buckets offline with zero network calls
                online.set(false)
                val callsBeforeOffline = networkCalls.size
                loader.memoryCache?.clear()

                val offlineSmall = loader.execute(
                    ImageRequest.Builder(context)
                        .data(searchThumb)
                        .size(544)
                        .precision(coil.size.Precision.INEXACT)
                        .allowHardware(false)
                        .build()
                ) as SuccessResult
                assertEquals(coil.decode.DataSource.DISK, offlineSmall.dataSource)
                assertTrue((offlineSmall.drawable as BitmapDrawable).bitmap.width in 544..1200)
                assertEquals(callsBeforeOffline, networkCalls.size)
            }
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun offlineExpandedRequestFallsBackToSmallCacheWithoutPoisoningHighResSlot() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val online = AtomicBoolean(true)

        val loader = buildTestLoader(online) { url ->
            when {
                url.contains("w256-h256") -> 200 to pngBytes(256, 256)
                else -> 504 to null
            }
        }

        try {
            // Warm Robolectric native Skia graphics outside the 15s Coil execution budget.
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).recycle()
            runWithMainLooperPumped {
                val url = "https://lh3.googleusercontent.com/offlinecover=w120-h120-l90-rj"
                val rowRes = loader.execute(
                    ImageRequest.Builder(context)
                        .data(url)
                        .size(256)
                        .allowHardware(false)
                        .build()
                ) as SuccessResult
                assertEquals(256, (rowRes.drawable as BitmapDrawable).bitmap.width)

                // Switch offline and clear memory cache, then open ExpandedPlayer (1200)
                online.set(false)
                loader.memoryCache?.clear()

                val fallbackRes = loader.execute(
                    ImageRequest.Builder(context)
                        .data(url)
                        .size(1200)
                        .precision(coil.size.Precision.INEXACT)
                        .allowHardware(false)
                        .build()
                ) as SuccessResult
                assertEquals(256, (fallbackRes.drawable as BitmapDrawable).bitmap.width)

                // Verify the high-res #b1200 disk cache key was NEVER poisoned with 256px bytes!
                val highKey = ArtworkUrlTransformer.bucketCacheKey(url, 1200)!!
                assertNull(loader.diskCache?.openSnapshot(highKey))
            }
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun youtubeThumbnailInterceptorFallsBackOn404ToSdOrHqDefault() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val online = AtomicBoolean(true)
        val attempts = AtomicInteger(0)

        val loader = buildTestLoader(online) { url ->
            attempts.incrementAndGet()
            when {
                url.contains("maxresdefault") -> 404 to null
                url.contains("hq720") -> 404 to null
                url.contains("sddefault") -> 200 to pngBytes(640, 480)
                else -> 404 to null
            }
        }

        try {
            // Warm Robolectric native Skia graphics outside the 15s Coil execution budget.
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).recycle()
            runWithMainLooperPumped {
                val res = loader.execute(
                    ImageRequest.Builder(context)
                        .data("https://i.ytimg.com/vi/TestVid12345/hqdefault.jpg")
                        .size(1200)
                        .precision(coil.size.Precision.INEXACT)
                        .allowHardware(false)
                        .build()
                )
                assertTrue(res is SuccessResult)
                val bmp = ((res as SuccessResult).drawable as BitmapDrawable).bitmap
                assertEquals(640, bmp.width)
                assertEquals(3, attempts.get())
            }
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun cacheManagerPreservesRawPngBytesLosslesslyWithoutRecompression() = runBlocking {
        val coversDir = File(tempFolder.newFolder("covers_raw"), "covers")
        val rawPng = pngBytes(1024, 1024, color = 0xFF123456.toInt())
        val cacheManager = ArtworkCacheManager()

        val saved = cacheManager.saveRawArtworkFile(coversDir, "song_raw_1", rawPng)
        assertNotNull(saved)
        assertEquals("png", saved!!.format)
        assertEquals(1024, saved.width)
        assertEquals(1024, saved.height)
        assertArrayEquals(rawPng, saved.file.readBytes())
    }
}
