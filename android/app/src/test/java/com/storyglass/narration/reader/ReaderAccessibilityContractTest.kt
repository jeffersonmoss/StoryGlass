package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderAccessibilityContractTest {
    @Test fun `compact chrome retains accessible targets and reader space`() {
        assertEquals(120, ReaderChromeContract.TOP_DP + ReaderChromeContract.BOTTOM_DP)
        assertEquals(ReaderChromeContract.TOTAL_DP, 120)
        assertTrue(ReaderChromeContract.MIN_TARGET_DP >= 48)
        assertTrue(ReaderTextScaleStore.MIN >= 75)
        assertTrue(ReaderTextScaleStore.MAX >= 200)
    }
}
