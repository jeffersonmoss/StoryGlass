package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderFollowControllerTest {
    @Test fun `inclusive hysteresis and target are exact`() {
        val follow = ReaderFollowController()
        assertEquals(FollowAction.None, follow.onNarrationEvent(10, .70f, true, true))
        assertEquals(FollowAction.None, follow.onNarrationEvent(10, .82f, true, true))
        val action = follow.onNarrationEvent(10, .69f, true, true) as FollowAction.ScrollToCanonical
        assertEquals(.75f, action.targetFraction)
        assertEquals(FollowAction.None, follow.onNarrationEvent(10, .70f, true, true))
        assertTrue(follow.onNarrationEvent(10, .821f, true, true) is FollowAction.ScrollToCanonical)
        assertEquals(.73f, ReaderFollowController.FINISH_LOWER_FRACTION)
        assertEquals(.77f, ReaderFollowController.FINISH_UPPER_FRACTION)
    }
    @Test fun `ordinary background and suspended reading never follows`() {
        val follow = ReaderFollowController()
        assertEquals(FollowAction.None, follow.onNarrationEvent(1, null, false, true))
        assertEquals(FollowAction.None, follow.onNarrationEvent(1, null, true, false))
        follow.onUserScroll(true)
        assertEquals(FollowAction.None, follow.onNarrationEvent(1, null, true, true))
        follow.recenter()
        assertTrue(follow.onNarrationEvent(1, null, true, true) is FollowAction.ScrollToCanonical)
    }

    @Test fun `manual scrolling suspends follow even while paused`() {
        val follow = ReaderFollowController()
        follow.onUserScroll(false)
        assertTrue(follow.suspended)
        assertEquals(FollowAction.None, follow.onNarrationEvent(400, null, false, true))
        follow.recenter()
        assertTrue(!follow.suspended)
    }
}
