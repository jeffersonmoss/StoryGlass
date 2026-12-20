package com.storyglass.narration.playback.imported

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationSourceSelectionTest {
    @Test fun `attached audiobook is default when available`() {
        assertEquals(
            CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK,
            NarrationSourceSelection.resolve(null, audiobookAvailable = true)
        )
    }

    @Test fun `explicit Android voice persists while stale audiobook choice falls back safely`() {
        assertEquals(
            CanonicalNarrationEngine.SOURCE_GENERATED_TTS,
            NarrationSourceSelection.resolve(CanonicalNarrationEngine.SOURCE_GENERATED_TTS, audiobookAvailable = true)
        )
        assertEquals(
            CanonicalNarrationEngine.SOURCE_GENERATED_TTS,
            NarrationSourceSelection.resolve(CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK, audiobookAvailable = false)
        )
    }

    @Test fun `only production source identifiers are accepted`() {
        assertTrue(NarrationSourceSelection.isSupported(CanonicalNarrationEngine.SOURCE_GENERATED_TTS))
        assertTrue(NarrationSourceSelection.isSupported(CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK))
        assertFalse(NarrationSourceSelection.isSupported("unknown"))
    }
}
