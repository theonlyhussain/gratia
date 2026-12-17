package com.gratia.music.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.gratia.music.GratiaApp

/**
 * Handles in-notification Cancel actions for ongoing audio downloads.
 */
class DownloadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL_DOWNLOAD) return
        val key = intent.getStringExtra(EXTRA_DOWNLOAD_KEY)?.takeIf { it.isNotBlank() } ?: return
        GratiaApp.instance.downloadManager.cancelDownload(key)
    }

    companion object {
        const val ACTION_CANCEL_DOWNLOAD = "com.gratia.music.download.ACTION_CANCEL_DOWNLOAD"
        const val EXTRA_DOWNLOAD_KEY = "extra_download_key"
    }
}
