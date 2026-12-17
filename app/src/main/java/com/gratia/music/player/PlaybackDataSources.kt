package com.gratia.music.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import com.gratia.music.provider.ytmusic.innertube.PlayerClient

/**
 * The data source chain every player read goes through, in one place so the
 * player and read-ahead cannot drift apart:
 *
 * 1. HTTP/HTTPS streams pass through our single [PlaybackAudioCache]
 *    (`CacheDataSource` backed by one `SimpleCache` in `cacheDir/audio_cache`),
 *    reading/writing upstream via [ResolvingDataSource] -> [ChunkedDataSource] -> [DefaultHttpDataSource].
 * 2. Local (`file://`, `content://`, filesystem paths) and explicitly downloaded
 *    tracks read directly via [DefaultDataSource] so they never duplicate inside `audio_cache`.
 */
@UnstableApi
object PlaybackDataSources {

    const val STREAM_CHUNK_BYTES = 2L * 1024 * 1024

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    fun create(context: Context): DataSource.Factory {
        val appContext = context.applicationContext
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(true)

        val chunked = ChunkedDataSource.Factory(http, STREAM_CHUNK_BYTES)

        val resolving = ResolvingDataSource.Factory(chunked) { dataSpec ->
            val url = dataSpec.uri.toString()
            if (!url.startsWith("http", ignoreCase = true)) {
                dataSpec
            } else {
                dataSpec.buildUpon()
                    .setHttpRequestHeaders(PlayerClient.forStreamUrl(url).mediaHeaders())
                    .build()
            }
        }

        val localFactory = DefaultDataSource.Factory(appContext, resolving)
        val cachedHttpFactory = PlaybackAudioCache.getInstance(appContext)
            .cacheDataSourceFactory(upstreamFactory = resolving)

        return DataSource.Factory {
            object : DataSource {
                private var active: DataSource? = null
                private val listeners = mutableListOf<TransferListener>()

                override fun addTransferListener(transferListener: TransferListener) {
                    listeners.add(transferListener)
                    active?.addTransferListener(transferListener)
                }

                override fun open(dataSpec: DataSpec): Long {
                    val scheme = dataSpec.uri.scheme?.lowercase()
                    val delegate = if (scheme == "http" || scheme == "https") {
                        cachedHttpFactory.createDataSource()
                    } else {
                        localFactory.createDataSource()
                    }
                    listeners.forEach { delegate.addTransferListener(it) }
                    active = delegate
                    return delegate.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    active?.read(buffer, offset, length) ?: -1

                override fun getUri() = active?.uri

                override fun getResponseHeaders(): Map<String, List<String>> =
                    active?.responseHeaders ?: emptyMap()

                override fun close() {
                    try {
                        active?.close()
                    } finally {
                        active = null
                    }
                }
            }
        }
    }
}
