package com.storyglass.narration.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NarrationAudioFocusTest {
    private var playing = false
    private var deferredPlay = false
    private var position = 100L
    private var resumed = 0
    private var resumeCancellations = 0
    private var awaitingFocusWhenPaused = false
    private lateinit var manager: AudioManager
    private var ownsCommunicationMode = false
    private val modes = mutableListOf<Int>()
    private lateinit var focus: NarrationAudioFocus

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        manager = context.getSystemService(AudioManager::class.java)
        manager.mode = AudioManager.MODE_NORMAL
        focus = NarrationAudioFocus(manager, Handler(Looper.getMainLooper()),
            playbackRequested = { playing || deferredPlay },
            pause = {
                awaitingFocusWhenPaused = focus.awaitingFocusToResume
                playing = false
                deferredPlay = false
            },
            resume = {
                assertFalse(focus.awaitingFocusToResume)
                resumed++
                playing = true
            },
            onResumeCancelled = {
                assertFalse(focus.awaitingFocusToResume)
                resumeCancellations++
            },
            ownsCommunicationMode = { ownsCommunicationMode },
            onAudioModeChange = { modes.add(it) })
        assertTrue(focus.permitPlayback())
    }

    private fun mode(value: Int) {
        manager.mode = value
        focus.audioModeChanged(value)
    }

    private fun advance() { if (playing) position += 1000 }

    @Test fun notificationDuckingAndTransientLossPauseClockAndResumeOnlyAfterGain() {
        for (loss in listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)) {
            playing = true
            val before = position
            focus.focusChanged(loss)
            advance()
            assertFalse(playing)
            assertEquals(before, position)
            assertTrue(focus.awaitingFocusToResume)
            assertTrue(awaitingFocusWhenPaused)
            assertFalse(focus.permitPlayback())
            focus.focusChanged(loss) // repeated loss must not overwrite the original resume intent
            focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
            assertTrue(playing)
            advance()
            assertEquals(before + 1000, position)
        }
        assertEquals(2, resumed)
        assertEquals(0, resumeCancellations)
    }

    @Test fun manualPauseDuringAlarmCancelsResumeAndDeferredPlay() {
        playing = true
        deferredPlay = true
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focus.userPause()
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        advance()
        assertFalse(playing)
        assertFalse(deferredPlay)
        assertEquals(100, position)
        assertEquals(0, resumed)
        assertEquals(1, resumeCancellations)
    }

    @Test fun alreadyPausedPlaybackNeverStartsOnFocusGain() {
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(focus.awaitingFocusToResume)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(playing)
        assertEquals(0, resumed)
    }

    @Test fun bufferingPlayIntentCanResumeButPermanentLossCannotAutoResume() {
        deferredPlay = true
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(deferredPlay)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(playing)
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(playing)
        assertFalse(focus.permitPlayback())
        assertEquals(1, resumed)
        focus.userPlay()
        assertTrue(focus.permitPlayback())
    }

    @Test fun sourceReplacementAndReleaseInvalidateOldResumeAndLateCallbacks() {
        playing = true
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focus.cancelResume()
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(playing)
        focus.release()
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(focus.permitPlayback())
        assertEquals(0, resumed)
        assertEquals(1, resumeCancellations)
    }

    @Test fun permanentLossDuringAnInterruptionReleasesTheResumeHold() {
        playing = true
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(focus.awaitingFocusToResume)
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(playing)
        assertEquals(0, resumed)
        assertEquals(1, resumeCancellations)
    }

    @Test fun ownPocketAskFocusHandoffDoesNotInterruptItself() {
        playing = true
        focus.userPause()
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        // Stale callbacks for the abandoned narration request cannot cancel an Ask operation.
        assertTrue(playing)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, focus.request.audioAttributes.contentType)
        assertEquals(AudioAttributes.USAGE_MEDIA, focus.request.audioAttributes.usage)
        assertTrue(focus.request.willPauseWhenDucked())
    }

    @Test fun ringToCallToNormalPausesClockAndResumesOnce() {
        focus.startMonitoringAudioMode()
        playing = true
        mode(AudioManager.MODE_RINGTONE)
        advance()
        assertEquals(100L, position)
        assertTrue(focus.awaitingFocusToResume)
        assertFalse(focus.permitPlayback())
        mode(AudioManager.MODE_IN_CALL)
        mode(AudioManager.MODE_NORMAL)
        mode(AudioManager.MODE_NORMAL)
        assertTrue(playing)
        assertEquals(1, resumed)
        assertEquals(listOf(AudioManager.MODE_NORMAL, AudioManager.MODE_RINGTONE,
            AudioManager.MODE_IN_CALL, AudioManager.MODE_NORMAL), modes)
        advance()
        assertEquals(1100L, position)
    }

    @Test fun focusAndModeInterruptionsWaitForBothInEitherOrder() {
        for (modeFirst in listOf(true, false)) {
            playing = true
            if (modeFirst) mode(AudioManager.MODE_RINGTONE)
            focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            if (!modeFirst) mode(AudioManager.MODE_RINGTONE)
            if (modeFirst) {
                focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
                assertFalse(playing)
                mode(AudioManager.MODE_NORMAL)
            } else {
                mode(AudioManager.MODE_NORMAL)
                assertFalse(playing)
                focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
            }
            assertTrue(playing)
        }
        assertEquals(2, resumed)
    }

    @Test fun pauseCancelAndPermanentLossDuringCallPreventResume() {
        for (cancel in listOf(false, true)) {
            playing = true
            mode(AudioManager.MODE_IN_CALL)
            if (cancel) focus.cancelResume() else focus.userPause()
            mode(AudioManager.MODE_NORMAL)
            assertFalse(playing)
            assertEquals(0, resumed)
            assertTrue(focus.permitPlayback())
        }
        playing = true
        mode(AudioManager.MODE_IN_CALL)
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS)
        mode(AudioManager.MODE_NORMAL)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(playing)
        assertEquals(0, resumed)
        assertEquals(3, resumeCancellations)
    }

    @Test fun earlyAndDuplicateGainCannotResumeWhileManagerReportsCall() {
        playing = true
        focus.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        manager.mode = AudioManager.MODE_IN_CALL // mode callback has not arrived yet
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(playing)
        assertTrue(focus.awaitingFocusToResume)
        mode(AudioManager.MODE_NORMAL)
        focus.focusChanged(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(playing)
        assertEquals(1, resumed)
    }

    @Test fun queuedPlayResumesAfterCallButInitiallyPausedDoesNot() {
        mode(AudioManager.MODE_RINGTONE)
        mode(AudioManager.MODE_NORMAL)
        assertEquals(0, resumed)
        deferredPlay = true
        mode(AudioManager.MODE_IN_CALL)
        assertFalse(deferredPlay)
        mode(AudioManager.MODE_NORMAL)
        assertTrue(playing)
        assertEquals(1, resumed)
    }

    @Test fun cachedFocusCannotResumeIfAndroidDeniesFocusAfterCall() {
        playing = true
        mode(AudioManager.MODE_IN_CALL)
        shadowOf(manager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        mode(AudioManager.MODE_NORMAL)
        assertFalse(playing)
        assertFalse(focus.awaitingFocusToResume)
        assertEquals(1, resumeCancellations)
        assertEquals(focus.request, shadowOf(manager).lastAbandonedAudioFocusRequest)
    }

    @Test fun locallyOwnedCommunicationModeDoesNotPausePlayback() {
        playing = true
        ownsCommunicationMode = true
        mode(AudioManager.MODE_IN_COMMUNICATION)
        assertTrue(playing)
        assertTrue(focus.permitPlayback())
        assertFalse(focus.awaitingFocusToResume)
        ownsCommunicationMode = false
        focus.audioModeChanged(AudioManager.MODE_IN_COMMUNICATION)
        assertFalse(playing)
        mode(AudioManager.MODE_NORMAL)
        assertEquals(1, resumed)
    }
}
