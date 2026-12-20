package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReturnToNarrationControlTest {
    @Test fun `right swipe hides visible control and left swipe restores hidden control`() {
        assertEquals(ReturnControlSwipe.HIDE, classifyReturnControlSwipe(false, 0f, 0f, 80f, 2f))
        assertEquals(ReturnControlSwipe.RESTORE, classifyReturnControlSwipe(true, 80f, 0f, 0f, 2f))
    }

    @Test fun `vertical movement taps and wrong direction do not change visibility`() {
        assertEquals(ReturnControlSwipe.NONE, classifyReturnControlSwipe(false, 0f, 0f, 4f, 80f))
        assertEquals(ReturnControlSwipe.NONE, classifyReturnControlSwipe(false, 0f, 0f, 8f, 0f))
        assertEquals(ReturnControlSwipe.NONE, classifyReturnControlSwipe(false, 80f, 0f, 0f, 0f))
        assertEquals(ReturnControlSwipe.NONE, classifyReturnControlSwipe(true, 0f, 0f, 80f, 0f))
    }
}
