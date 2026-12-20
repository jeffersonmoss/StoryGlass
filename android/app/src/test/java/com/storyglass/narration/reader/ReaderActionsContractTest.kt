package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderActionsContractTest {
    @Test fun `compact console keeps approved hierarchy`() {
        assertEquals(listOf("Ask", "Appearance", "Text size", "Narration", "Playback and position", "Find and go to", "Library and help"), ReaderActionsContract.sections)
        assertEquals(listOf("Find or go to", "Bookmarks", "Recent sessions", "Settings", "How to use"), ReaderActionsContract.utilities)
        assertEquals(7, ReaderActionsContract.SIZE_STEPS)
    }
}
