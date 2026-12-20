package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CanonicalWordIndexTest {
    @Test fun `maps exact unicode UTF16 word starts and rejects whitespace`() {
        val text = "Alpha 𝒜lpha café. Next"
        assertEquals(6, CanonicalWordIndex.startAt(text, 7))
        assertEquals(13, CanonicalWordIndex.startAt(text, 16))
        assertNull(CanonicalWordIndex.startAt(text, 5))
        assertEquals(19, CanonicalWordIndex.next(text, 13))
        assertEquals(13, CanonicalWordIndex.previous(text, 19))
    }
}
