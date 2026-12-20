package com.storyglass.narration.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfirmedCanonicalOffsetTest {
    @Test fun retainsRestoredPositionUntilCanonicalLengthLoads() {
        assertEquals(933, confirmedCanonicalOffset(offset = 933, canonicalLength = null))
    }

    @Test fun boundsPositionOnceCanonicalLengthIsKnown() {
        assertEquals(100, confirmedCanonicalOffset(offset = 933, canonicalLength = 100))
    }

    @Test fun preservesKnownEmptyCanonicalLength() {
        assertEquals(0, confirmedCanonicalOffset(offset = 933, canonicalLength = 0))
    }
}
