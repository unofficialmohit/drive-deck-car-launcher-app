package com.drivedeck.launcher.music

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.drivedeck.launcher.drive.AudioSource
import com.drivedeck.launcher.drive.DriveService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BluetoothMusicControllerTest {

    @Test
    fun controllerLifecycle_doesNotCrashOnDevice() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val controller = BluetoothMusicController(
                context = context,
                onChanged = {},
                onPlaybackStarted = {},
            )
            controller.start()
            controller.refresh()
            assertEquals(0L, controller.positionMs())
            assertNull(controller.currentArt)
            controller.release()
        }
    }

    @Test
    fun driveService_switchesAudioSourceBetweenLocalAndBluetooth() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, DriveService::class.java)
        val latch = java.util.concurrent.CountDownLatch(1)
        var binder: DriveService.DriveBinder? = null

        val conn = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                binder = service as? DriveService.DriveBinder
                latch.countDown()
            }

            override fun onServiceDisconnected(name: android.content.ComponentName?) {}
        }

        context.bindService(intent, conn, android.content.Context.BIND_AUTO_CREATE)
        assert(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val driveBinder = binder
        assertNotNull(driveBinder)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            driveBinder!!.controls.setAudioSource(AudioSource.BLUETOOTH)
        }
        assertEquals(AudioSource.BLUETOOTH, driveBinder!!.state.value.audioSource)

        instrumentation.runOnMainSync {
            driveBinder.controls.setAudioSource(AudioSource.LOCAL)
        }
        assertEquals(AudioSource.LOCAL, driveBinder.state.value.audioSource)
        assertFalse(driveBinder.state.value.isPlaying)

        context.unbindService(conn)
    }

    @Test
    fun mediaSessionCommands_goToBluetoothWhileItIsTheSource() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val received = java.util.Collections.synchronizedList(mutableListOf<String>())
        val latch = java.util.concurrent.CountDownLatch(2)
        var redirectActive = true
        var controller: MusicController? = null

        instrumentation.runOnMainSync {
            val mc = MusicController(context) {}
            mc.transportRedirect = object : MusicController.TransportRedirect {
                override val active get() = redirectActive
                override fun play() { received += "play"; latch.countDown() }
                override fun pause() { received += "pause"; latch.countDown() }
                override fun next() { received += "next"; latch.countDown() }
                override fun previous() { received += "previous"; latch.countDown() }
                override fun seekTo(ms: Long) { received += "seek"; latch.countDown() }
            }
            mc.session.isActive = true
            // Same path as steering-wheel keys and the notification's buttons.
            mc.session.controller.transportControls.skipToNext()
            mc.session.controller.transportControls.play()
            controller = mc
        }
        assert(latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(listOf("next", "play"), received.toList())

        // Local source again: the Bluetooth player must not receive anything.
        redirectActive = false
        instrumentation.runOnMainSync { controller!!.session.controller.transportControls.skipToNext() }
        Thread.sleep(500)
        assertEquals(listOf("next", "play"), received.toList())

        instrumentation.runOnMainSync { controller!!.release() }
    }

    /** The phone's song title/artist/album/cover/state reach DriveDeck, and changes follow. */
    @Test
    fun bluetoothTrackNameArtistAndArtAreRead() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var phone: android.support.v4.media.session.MediaSessionCompat? = null
        var bt: BluetoothMusicController? = null
        var started = 0

        fun meta(title: String, artist: String) = android.support.v4.media.MediaMetadataCompat.Builder()
            .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
            .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ALBUM, "Brahmastra")
            .putLong(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_DURATION, 268_000L)
            .putBitmap(
                android.support.v4.media.MediaMetadataCompat.METADATA_KEY_ALBUM_ART,
                android.graphics.Bitmap.createBitmap(1000, 1000, android.graphics.Bitmap.Config.ARGB_8888),
            )
            .build()

        fun state(s: Int, pos: Long) = android.support.v4.media.session.PlaybackStateCompat.Builder()
            .setState(s, pos, 1f)
            .build()

        // A fake "phone" playing a song over AVRCP.
        instrumentation.runOnMainSync {
            val p = android.support.v4.media.session.MediaSessionCompat(context, "FakePhone")
            p.setMetadata(meta("Kesariya", "Arijit Singh"))
            p.setPlaybackState(state(android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING, 42_000L))
            p.isActive = true
            phone = p
            val c = BluetoothMusicController(context, onChanged = {}, onPlaybackStarted = { started++ })
            c.assumeConnectedForTest()
            c.attachBrowserController(android.support.v4.media.session.MediaControllerCompat(context, p.sessionToken))
            bt = c
        }
        instrumentation.runOnMainSync {
            val c = bt!!
            assertEquals("Kesariya", c.currentTrack?.title)
            assertEquals("Arijit Singh", c.currentTrack?.artist)
            assertEquals("Brahmastra", c.currentTrack?.album)
            assertEquals(268_000L, c.durationMs)
            assertEquals(true, c.isPlaying)
            assertEquals(1, started)
            assert(c.positionMs() >= 42_000L)
            val art = c.currentArt!!
            assert(art.width <= 256 && art.height <= 256) // shrunk for a 1 GB head unit
            assertEquals(android.graphics.Bitmap.Config.RGB_565, art.config)
        }

        // Next song on the phone → DriveDeck follows.
        instrumentation.runOnMainSync { phone!!.setMetadata(meta("Apna Bana Le", "Arijit Singh")) }
        waitUntil(instrumentation) { bt!!.currentTrack?.title == "Apna Bana Le" }

        // Paused on the phone → DriveDeck shows paused.
        instrumentation.runOnMainSync {
            phone!!.setPlaybackState(state(android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED, 50_000L))
        }
        waitUntil(instrumentation) { !bt!!.isPlaying }

        instrumentation.runOnMainSync {
            bt!!.release()
            phone!!.release()
        }
    }

    @Test
    fun blankMetadataTitleFallsBackToDisplayTitleAndQueue_andPausedPhoneIsNotStarted() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var phone: android.support.v4.media.session.MediaSessionCompat? = null
        var bt: BluetoothMusicController? = null
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val latch = java.util.concurrent.CountDownLatch(1)

        instrumentation.runOnMainSync {
            val p = android.support.v4.media.session.MediaSessionCompat(context, "FakePhoneFallback")
            p.setCallback(
                object : android.support.v4.media.session.MediaSessionCompat.Callback() {
                    override fun onPlay() {
                        events += "play"
                        latch.countDown()
                    }

                    override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                        @Suppress("DEPRECATION")
                        val key = mediaButtonEvent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT)
                        if (key?.action == android.view.KeyEvent.ACTION_UP) {
                            events += "key:${key.keyCode}"
                            latch.countDown()
                        }
                        return true
                    }
                },
            )
            // Blank METADATA_KEY_TITLE must fall back to DISPLAY_TITLE + DISPLAY_SUBTITLE.
            p.setMetadata(
                android.support.v4.media.MediaMetadataCompat.Builder()
                    .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_TITLE, "   ")
                    .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, "Tum Hi Ho")
                    .putString(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, "Arijit Singh")
                    .build(),
            )
            p.setPlaybackState(
                android.support.v4.media.session.PlaybackStateCompat.Builder()
                    .setState(android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED, 1_000L, 1f)
                    .setActions(
                        android.support.v4.media.session.PlaybackStateCompat.ACTION_PLAY or
                            android.support.v4.media.session.PlaybackStateCompat.ACTION_PLAY_PAUSE,
                    )
                    .build(),
            )
            p.isActive = true
            phone = p

            val c = BluetoothMusicController(context, onChanged = {}, onPlaybackStarted = {})
            c.assumeConnectedForTest()
            c.attachBrowserController(android.support.v4.media.session.MediaControllerCompat(context, p.sessionToken))
            bt = c
        }

        instrumentation.runOnMainSync {
            val c = bt!!
            assertEquals("Tum Hi Ho", c.currentTrack?.title)
            assertEquals("Arijit Singh", c.currentTrack?.artist)
            // A paused phone isn't streaming (nothing may start it but a button press).
            assertEquals(false, c.isPhoneStreaming())

            // When playback state is NONE, playPause() must dispatch KEYCODE_MEDIA_PLAY_PAUSE.
            phone!!.setPlaybackState(
                android.support.v4.media.session.PlaybackStateCompat.Builder()
                    .setState(android.support.v4.media.session.PlaybackStateCompat.STATE_NONE, 0L, 0f)
                    .build(),
            )
        }
        waitUntil(instrumentation) { !bt!!.isPlaying }
        instrumentation.runOnMainSync { bt!!.playPause() }

        assert(latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(events.contains("play"))
        assert(events.contains("key:${android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE}"))

        instrumentation.runOnMainSync {
            bt!!.release()
            phone!!.release()
        }
    }

    private fun waitUntil(instrumentation: android.app.Instrumentation, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 3_000L
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return
            Thread.sleep(50)
        }
        throw AssertionError("condition not met within 3 s")
    }
}
