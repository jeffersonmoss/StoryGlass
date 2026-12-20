package com.storyglass.narration.playback

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NarrationCaptureDiagnosticsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    @Test fun reportsCaptureStartAndEndOnceWithoutChangingAudioModeOrVolume() {
        val counts = mutableListOf<Int>()
        val mode = manager.mode
        val volume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val observer = NarrationCaptureDiagnostics(manager, handler, counts::add)
        try {
            observer.start()
            observer.start()
            val capture = shadowOf(manager).createActiveRecordingConfiguration(7, 1, "test.dictation")
            shadowOf(manager).setActiveRecordingConfigurations(listOf(capture), true)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(manager).setActiveRecordingConfigurations(listOf(capture), true)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(manager).setActiveRecordingConfigurations(emptyList(), true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(0, 1, 0), counts)
            assertEquals(mode, manager.mode)
            assertEquals(volume, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
            observer.close()
            shadowOf(manager).setActiveRecordingConfigurations(listOf(capture), true)
            shadowOf(Looper.getMainLooper()).idle()
            observer.start()
            assertEquals(listOf(0, 1, 0), counts)
        } finally { observer.close() }
    }

    @Test fun failingDiagnosticConsumerDoesNotEscapeIntoCaptureCallback() {
        val observer = NarrationCaptureDiagnostics(manager, handler) { error("synthetic storage failure") }
        try {
            observer.start()
            val capture = shadowOf(manager).createActiveRecordingConfiguration(8, 1, "test.dictation")
            shadowOf(manager).setActiveRecordingConfigurations(listOf(capture), true)
            shadowOf(Looper.getMainLooper()).idle()
        } finally { observer.close() }
    }
}
