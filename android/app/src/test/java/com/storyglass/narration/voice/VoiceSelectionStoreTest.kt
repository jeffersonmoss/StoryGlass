package com.storyglass.narration.voice

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoiceSelectionStoreTest {
    @Test fun `accepted identity persists privately and exactly`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = VoiceSelectionStore(context); store.clear()
        val identity = InstalledVoiceIdentity("engine", "voice", "en-US")
        store.saveAccepted(identity)
        assertEquals(identity, VoiceSelectionStore(context).load())
        assertTrue(store.isPrivate(context))
    }
}
