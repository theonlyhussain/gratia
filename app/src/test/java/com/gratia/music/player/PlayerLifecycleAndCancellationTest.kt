package com.gratia.music.player

import android.Manifest
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.collect.ImmutableList
import com.gratia.music.player.transition.GratiaPlayerEngine
import com.gratia.music.player.transition.TransitionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [33], application = Application::class)
class PlayerLifecycleAndCancellationTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `PlaybackService create and destroy complete cleanly without double release and clear engine hook`() {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        ShadowLooper.shadowMainLooper().idle()

        val service = controller.get()
        assertNotNull(service)
        assertNotNull(GratiaPlayerEngine.hook)

        // Destroy cleanly (must not double-release ExoPlayer via ForwardingPlayer + Engine)
        controller.destroy()
        ShadowLooper.shadowMainLooper().idle()

        assertNull(GratiaPlayerEngine.hook)

        // Calling destroy a second time must remain safe and idempotent
        service.onDestroy()
        ShadowLooper.shadowMainLooper().idle()
        assertNull(GratiaPlayerEngine.hook)
    }

    @Test
    fun `PlaybackService initializes safely when POST_NOTIFICATIONS is denied on Android 13 plus`() {
        val app = context.applicationContext as Application
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        ShadowLooper.shadowMainLooper().idle()

        val service = controller.get()
        service.onTaskRemoved(null)
        controller.destroy()
        ShadowLooper.shadowMainLooper().idle()
        assertNull(GratiaPlayerEngine.hook)
    }

    @Test
    fun `SafeMediaNotificationProvider catches async ForegroundServiceStartNotAllowedException without crashing`() {
        val app = context.applicationContext as Application
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        ShadowLooper.shadowMainLooper().idle()
        val service = controller.get()

        try {
            val field = PlaybackService::class.java.getDeclaredField("mediaSession").apply {
                isAccessible = true
            }
            val session = field.get(service) as MediaSession
            val dummyNotification = NotificationCompat.Builder(service, "test_ch")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Zombie")
                .build()
            val mediaNotification = MediaNotification(1001, dummyNotification)

            val capturingDelegate = object : MediaNotification.Provider {
                var capturedCallback: MediaNotification.Provider.Callback? = null
                override fun createNotification(
                    mediaSession: MediaSession,
                    customLayout: ImmutableList<CommandButton>,
                    actionFactory: MediaNotification.ActionFactory,
                    onNotificationChangedCallback: MediaNotification.Provider.Callback,
                ): MediaNotification {
                    capturedCallback = onNotificationChangedCallback
                    return mediaNotification
                }

                override fun handleCustomCommand(
                    session: MediaSession,
                    action: String,
                    extras: Bundle,
                ): Boolean = false
            }

            val safeProvider = service.SafeMediaNotificationProvider(capturingDelegate)
            val dummyActionFactory = object : MediaNotification.ActionFactory {
                override fun createMediaAction(
                    mediaSession: MediaSession,
                    icon: androidx.core.graphics.drawable.IconCompat,
                    title: CharSequence,
                    command: Int,
                ): NotificationCompat.Action =
                    NotificationCompat.Action.Builder(0, title, null).build()

                override fun createCustomAction(
                    mediaSession: MediaSession,
                    icon: androidx.core.graphics.drawable.IconCompat,
                    title: CharSequence,
                    customAction: String,
                    extras: Bundle,
                ): NotificationCompat.Action =
                    NotificationCompat.Action.Builder(0, title, null).build()

                override fun createCustomActionFromCustomCommandButton(
                    mediaSession: MediaSession,
                    customCommandButton: CommandButton,
                ): NotificationCompat.Action =
                    NotificationCompat.Action.Builder(0, customCommandButton.displayName, null).build()

                override fun createMediaActionPendingIntent(
                    mediaSession: MediaSession,
                    command: Long,
                ): android.app.PendingIntent = android.app.PendingIntent.getActivity(
                    service,
                    0,
                    android.content.Intent(),
                    android.app.PendingIntent.FLAG_IMMUTABLE,
                )
            }

            var callbackInvoked = false
            safeProvider.createNotification(
                session,
                ImmutableList.of(),
                dummyActionFactory,
                MediaNotification.Provider.Callback {
                    callbackInvoked = true
                    throw ForegroundServiceStartNotAllowedException("Simulated background bitmap callback")
                },
            )
            capturingDelegate.capturedCallback!!.onNotificationChanged(mediaNotification)
            ShadowLooper.shadowMainLooper().idle()

            assertTrue(callbackInvoked)
        } finally {
            controller.destroy()
            ShadowLooper.shadowMainLooper().idle()
        }
    }

    @Test
    fun `GratiaPlayerEngine release is idempotent and focus callbacks after release do not crash`() {
        val engine = GratiaPlayerEngine(context)
        engine.initialize()
        assertEquals(engine, GratiaPlayerEngine.hook)

        // Attach and release TransitionController alongside engine
        val tc = TransitionController(engine)
        tc.updateCrossfadeDuration(3000)

        tc.release()
        tc.release()
        assertFalse(tc.isInDestructiveState())

        engine.release()
        assertNull(GratiaPlayerEngine.hook)

        // Second release must no-op cleanly
        engine.release()
        assertNull(GratiaPlayerEngine.hook)

        // Late focus loss/gain callbacks after engine release must be ignored cleanly
        val focusField = GratiaPlayerEngine::class.java.getDeclaredField("focusChangeListener").apply {
            isAccessible = true
        }
        val focusListener = focusField.get(engine) as AudioManager.OnAudioFocusChangeListener
        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    }

    @Test
    fun `Uri fromFile properly percent-encodes reserved hash characters for Media3`() {
        val path = "/storage/emulated/0/Music/Artist #1/Track #2.flac"
        val encoded = Uri.fromFile(File(path)).toString()
        assertTrue("Encoded URI must preserve hash safely: $encoded", encoded.contains("%23"))
        assertFalse("Unescaped '#' would drop path fragment: $encoded", encoded.contains("#"))
    }
}
