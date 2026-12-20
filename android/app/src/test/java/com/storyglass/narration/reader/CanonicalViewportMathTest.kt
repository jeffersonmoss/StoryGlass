package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class CanonicalViewportMathTest {
    @Test fun `viewport target is exactly seventy five percent`() {
        assertEquals(-750, CanonicalViewportMath.targetScrollOffset(1000))
        assertEquals(.75f, CanonicalViewportMath.visibleFraction(750, 0, 1000)!!)
        assertEquals(.75f, CanonicalViewportMath.wordVisibleFraction(700, 0, 1000, 40f, 60f)!!)
        assertEquals(0f, CanonicalViewportMath.targetWordScrollDelta(700, 0, 1000, 40f, 60f))
        assertTrue(CanonicalViewportMath.isFinishedFraction(.73f))
        assertTrue(CanonicalViewportMath.isFinishedFraction(.77f))
        assertFalse(CanonicalViewportMath.isFinishedFraction(.729f))
        assertFalse(CanonicalViewportMath.isFinishedFraction(.771f))
    }
    @Test fun `word bounds use exact UTF sixteen offsets`() {
        val text = "zero café next"
        assertEquals(LocalWordBounds(5, 9), CanonicalViewportMath.localWordBounds(text, 7))
    }
    @Test fun `two thousand events remain bounded and deterministic`() {
        val follow = ReaderFollowController()
        repeat(2_000) { index ->
            val result = follow.onNarrationEvent(index, if (index % 2 == 0) .75f else .9f, true, true)
            if (index % 2 == 0) assertEquals(FollowAction.None, result)
            else assertEquals(index, (result as FollowAction.ScrollToCanonical).offset)
        }
    }

    @Test fun `end of book requires actual manual movement`() {
        assertFalse(CanonicalViewportMath.hasManualMovement(0 to 0, 0 to 0))
        assertTrue(CanonicalViewportMath.hasManualMovement(0 to 0, 0 to 1))
        assertFalse(CanonicalViewportMath.hasManualMovement(0 to 0, 0 to 0) &&
            CanonicalViewportMath.isAtEndOfBook(0, 0, 0, 240, 480))
        assertTrue(CanonicalViewportMath.isAtEndOfBook(0, 0, 240, 240, 480))
        assertFalse(CanonicalViewportMath.isAtEndOfBook(0, 1, 240, 240, 480))
    }

    @Test fun `book end allows trailing whitespace but rejects a partial window`() {
        assertTrue(CanonicalViewportMath.windowReachesBookEnd("alpha\n\n", 5))
        assertTrue(CanonicalViewportMath.windowReachesBookEnd("alpha   ", 5))
        assertFalse(CanonicalViewportMath.windowReachesBookEnd("alpha\n\nomega", 5))
    }
}
