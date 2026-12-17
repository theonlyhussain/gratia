package com.gratia.music.player

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.collect.ImmutableList
import com.gratia.music.GratiaApp
import com.gratia.music.MainActivity
import com.gratia.music.R
import com.gratia.music.player.transition.GratiaPlayerEngine
import com.gratia.music.player.transition.TransitionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service for background audio playback.
 * Provides media notification controls.
 * 
 * Lifecycle: Created by the system when a MediaController connects.
 * Destroyed when stopSelf() is called or the system kills it.
 * PlayerManager handles reconnection if this service restarts.
 */
class PlaybackService : MediaSessionService() {

    companion object {
        private const val TAG = "GratiaPlayer"
    }

    private var mediaSession: MediaSession? = null
    private var playerEngine: GratiaPlayerEngine? = null
    private var transitionController: TransitionController? = null
    private var observedAudioSessionPlayer: Player? = null
    private var playerSwapListener: ((Player) -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val audioSessionListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            Log.d(TAG, "PlaybackService: audio session changed to $audioSessionId")
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId != 0) {
                GratiaApp.instanceOrNull()?.equalizerManager?.attachToSession(audioSessionId)
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "PlaybackService.onCreate()")

        val baseNotificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_stat_gratia)
            }
        setMediaNotificationProvider(SafeMediaNotificationProvider(baseNotificationProvider))
        setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                Log.w(TAG, "Foreground service start restricted while backgrounded; suppressing fatal crash")
            }
        })

        val engine = GratiaPlayerEngine(this).apply {
            initialize()
        }
        playerEngine = engine
        
        val masterPlayer = engine.masterPlayer

        // Attach the equalizer to ExoPlayer's audio session
        val audioSessionId = engine.getAudioSessionId()
        if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId != 0) {
            Log.d(TAG, "PlaybackService: attaching EQ to session $audioSessionId")
            GratiaApp.instanceOrNull()?.equalizerManager?.attachToSession(audioSessionId)
        }

        // Track one listener instance on the active master player so swaps never accumulate duplicate listeners.
        observedAudioSessionPlayer = masterPlayer
        masterPlayer.addListener(audioSessionListener)
            
        val wrappedMasterPlayer = wrapPlayer(masterPlayer)
        mediaSession = MediaSession.Builder(this, wrappedMasterPlayer)
            .setSessionActivity(createSessionActivityPendingIntent())
            .setBitmapLoader(com.gratia.music.artwork.CoilMediaBitmapLoader(this))
            .build()

        val swapListener: (Player) -> Unit = { newPlayer ->
            Log.d(TAG, "Player swapped during transition. Updating MediaSession.")
            observedAudioSessionPlayer?.let { previous ->
                runCatching { previous.removeListener(audioSessionListener) }
            }
            observedAudioSessionPlayer = newPlayer
            newPlayer.addListener(audioSessionListener)

            val wrappedNewPlayer = wrapPlayer(newPlayer)
            mediaSession?.player = wrappedNewPlayer

            val newSessionId = engine.getAudioSessionId()
            if (newSessionId != C.AUDIO_SESSION_ID_UNSET && newSessionId != 0) {
                GratiaApp.instanceOrNull()?.equalizerManager?.attachToSession(newSessionId)
            }
        }
        playerSwapListener = swapListener
        engine.addPlayerSwapListener(swapListener)
        
        // Crossfade's next track comes from Gratia's own queue.
        //
        // The engine cannot see the queue — it holds one MediaItem at a time —
        // and a timeline lookup for "what follows" has always answered nothing.
        // This is the seam that makes the transition possible at all.
        engine.setNextItemProvider { currentMediaId ->
            runCatching {
                GratiaApp.instanceOrNull()?.playerManager?.resolveNextMediaItemForCrossfade(currentMediaId)
            }.getOrNull()
        }

        // A crossfade changes track without the app asking it to, so the app
        // state is told what happened rather than left describing the song that
        // just faded out.
        engine.addTrackTransitionedListener { mediaId ->
            GratiaApp.instanceOrNull()?.playerManager?.adoptEngineTrack(mediaId)
        }

        transitionController = TransitionController(engine)
        transitionController?.initialize()
        
        val settings = com.gratia.music.data.SettingsDataStore(this)
        serviceScope.launch {
            settings.crossfadeDurationFlow.collect { duration ->
                transitionController?.updateCrossfadeDuration(duration)
            }
        }
        
        Log.d(TAG, "PlaybackService: GratiaPlayerEngine + MediaSession created")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }
    
    private fun wrapPlayer(player: Player): Player {
        return object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }
            
            override fun hasNextMediaItem(): Boolean = true
            override fun hasPreviousMediaItem(): Boolean = true
            
            override fun seekToNextMediaItem() {
                Log.d(TAG, "seekToNextMediaItem intercepted from MediaSession")
                GratiaApp.instanceOrNull()?.playerManager?.nextSong()
            }
            
            override fun seekToPreviousMediaItem() {
                Log.d(TAG, "seekToPreviousMediaItem intercepted from MediaSession")
                GratiaApp.instanceOrNull()?.playerManager?.prevSong()
            }

            override fun seekToNext() {
                Log.d(TAG, "seekToNext intercepted from MediaSession")
                GratiaApp.instanceOrNull()?.playerManager?.nextSong()
            }

            override fun seekToPrevious() {
                Log.d(TAG, "seekToPrevious intercepted from MediaSession")
                GratiaApp.instanceOrNull()?.playerManager?.prevSong()
            }
        }
    }

    private fun createSessionActivityPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Guards Media3's asynchronous artwork-loaded notification updates against Android 12+
     * [ForegroundServiceStartNotAllowedException]. MediaSessionService wraps synchronous
     * `onUpdateNotification` calls, but async bitmap callbacks in Media3 1.5.x invoke
     * `startForegroundService` on the main looper outside that try/catch.
     */
    @UnstableApi
    internal inner class SafeMediaNotificationProvider(
        private val delegate: MediaNotification.Provider,
    ) : MediaNotification.Provider {
        override fun createNotification(
            mediaSession: MediaSession,
            customLayout: ImmutableList<CommandButton>,
            actionFactory: MediaNotification.ActionFactory,
            onNotificationChangedCallback: MediaNotification.Provider.Callback,
        ): MediaNotification {
            val guardedCallback = MediaNotification.Provider.Callback { updatedNotification ->
                val dispatch = Runnable {
                    try {
                        onNotificationChangedCallback.onNotificationChanged(updatedNotification)
                    } catch (e: IllegalStateException) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            e is ForegroundServiceStartNotAllowedException
                        ) {
                            Log.w(
                                TAG,
                                "Blocked background startForegroundService on notification update; " +
                                    "posting non-foreground update instead",
                                e,
                            )
                            postFallbackNotificationIfPermitted(updatedNotification)
                        } else {
                            throw e
                        }
                    }
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    dispatch.run()
                } else {
                    mainHandler.post(dispatch)
                }
            }
            return delegate.createNotification(mediaSession, customLayout, actionFactory, guardedCallback)
        }

        override fun handleCustomCommand(
            session: MediaSession,
            action: String,
            extras: Bundle,
        ): Boolean = delegate.handleCustomCommand(session, action, extras)
    }

    private fun postFallbackNotificationIfPermitted(mediaNotification: MediaNotification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(this)
                .notify(mediaNotification.notificationId, mediaNotification.notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to post fallback media notification: ${e.message}")
        }
    }

    override fun onDestroy() {
        Log.d(TAG, "PlaybackService.onDestroy()")
        clearListener()
        transitionController?.release()
        transitionController = null
        playerSwapListener?.let { listener -> playerEngine?.removePlayerSwapListener(listener) }
        playerSwapListener = null
        observedAudioSessionPlayer?.let { player ->
            runCatching { player.removeListener(audioSessionListener) }
        }
        observedAudioSessionPlayer = null
        // GratiaPlayerEngine owns playerA and playerB exclusively; never call release() via ForwardingPlayer.
        mediaSession?.release()
        mediaSession = null
        playerEngine?.release()
        playerEngine = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED) {
            Log.d(TAG, "PlaybackService.onTaskRemoved(): stopping (player idle/ended)")
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            Log.d(TAG, "PlaybackService.onTaskRemoved(): keeping alive (still playing)")
        }
    }
}

