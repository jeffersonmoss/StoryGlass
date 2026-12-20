package com.storyglass.narration.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskGestureArbiterTest {
    @Test fun `a lone single tap candidate survives`() {
        val arbiter = AskGestureArbiter()
        assertTrue(arbiter.singleTapSurvives(candidateUptimeMillis = 1_000L))
    }

    @Test fun `a double tap invalidates both of its single tap candidates`() {
        val arbiter = AskGestureArbiter()
        val firstUp = 1_000L
        val secondUp = 1_120L
        arbiter.recordDoubleTap(secondUp)
        assertFalse("first tap of a double tap must not dictate", arbiter.singleTapSurvives(firstUp))
        assertFalse("second tap of a double tap must not dictate", arbiter.singleTapSurvives(secondUp))
    }

    @Test fun `a later true single tap survives an earlier double tap`() {
        val arbiter = AskGestureArbiter()
        arbiter.recordDoubleTap(1_120L)
        assertTrue(arbiter.singleTapSurvives(2_400L))
    }

    @Test fun `an older double tap record never revives an invalidated candidate`() {
        val arbiter = AskGestureArbiter()
        arbiter.recordDoubleTap(3_000L)
        arbiter.recordDoubleTap(1_000L)
        assertFalse(arbiter.singleTapSurvives(2_900L))
        assertTrue(arbiter.singleTapSurvives(3_100L))
    }
}
