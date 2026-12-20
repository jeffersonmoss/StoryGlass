package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderBackgroundResumeTest {
    @Test fun resumeBeforeRoomRestartsWaitsForThePausedListeningRow() {
        val resume = ReaderBackgroundResume()
        resume.leave(400, 300, false)
        repeat(3) { assertNull(resume.observe(true, 400, 300, false)) }
        assertEquals(840, resume.observe(true, 840, 300, false))
        assertNull(resume.observe(true, 840, 300, false))
    }

    @Test fun aManualGestureCancelsAnUnchangedPendingReturn() {
        val resume = ReaderBackgroundResume()
        resume.leave(120, 120, false)
        assertNull(resume.observe(true, 120, 120, false))
        resume.cancel()
        assertNull(resume.observe(true, 300, 300, false))
    }

    @Test fun pauseEventAndStoppedFramesKeepOriginalPointUntilFocusReturns() {
        val resume = ReaderBackgroundResume()
        resume.leave(800, 750, false)
        resume.leave(710, 700, false)
        assertNull(resume.observe(false, 710, 700, false))
        assertEquals(710, resume.observe(true, 710, 700, false))
    }

    @Test fun returningPausedFollowsBackgroundEstimateEvenWithoutANewConfirmedAnchor() {
        val resume = ReaderBackgroundResume()
        assertNull(resume.observe(true, 100, 80, false))
        assertNull(resume.observe(false, 100, 80, false))
        assertNull(resume.observe(false, 700, 80, false))
        assertEquals(700, resume.observe(true, 700, 80, false))
        assertNull(resume.observe(true, 710, 80, false))
    }

    @Test fun manualReadingAndUnchangedAppSwitchesKeepTheirScreen() {
        val resume = ReaderBackgroundResume()
        resume.observe(true, 400, 80, true)
        resume.observe(false, 400, 80, true)
        assertNull(resume.observe(true, 400, 120, true))
        resume.observe(false, 400, 120, false)
        assertNull(resume.observe(true, 400, 120, false))
    }

    @Test fun backgroundRewindAndNarrationTakeoverAlsoRecenter() {
        val resume = ReaderBackgroundResume()
        resume.observe(true, 700, 680, false)
        resume.observe(false, 700, 680, false)
        assertEquals(300, resume.observe(true, 300, 280, false))
        resume.observe(false, 300, 280, true)
        assertEquals(300, resume.observe(true, 300, 280, false))
    }
}
