package com.storyglass.narration.voice

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoiceCoordinatorTest {
    @Test fun `selection persists only after acceptance and rebuilds confirmed paused offset`() {
        val store = VoiceSelectionStore(ApplicationProvider.getApplicationContext()).also { it.clear() }
        val backend = FakeBackend(314, true)
        val identity = InstalledVoiceIdentity("engine", "voice", "en-US")
        assertTrue(VoiceCoordinator(store, backend).select(identity) is VoiceSelectionResult.Accepted)
        assertEquals(identity, store.load()); assertEquals(314, backend.rebuilt)
    }
    @Test fun `unavailable selection is not persisted and old voice rebuilds`() {
        val store = VoiceSelectionStore(ApplicationProvider.getApplicationContext()).also { it.clear() }
        val backend = FakeBackend(271, false)
        assertTrue(VoiceCoordinator(store, backend).select(InstalledVoiceIdentity("engine", "missing", "en-US")) is VoiceSelectionResult.Unavailable)
        assertNull(store.load()); assertEquals(271, backend.rebuilt)
    }
    private class FakeBackend(private val offset: Int, private val accepted: Boolean) : InstalledVoiceBackend {
        var rebuilt = -1
        override fun confirmedOffsetAndPause() = offset
        override fun accept(identity: InstalledVoiceIdentity) = accepted
        override fun rebuildPausedAt(confirmedOffset: Int) { rebuilt = confirmedOffset }
        override fun previewGenerated(identity: InstalledVoiceIdentity?, phrase: String, completion: () -> Unit): Boolean { assertEquals(VoicePreview.GENERATED_PHRASE, phrase); completion(); return true }
    }
}
