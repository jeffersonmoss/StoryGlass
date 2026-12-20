package com.storyglass.narration.playback.imported

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AttachedAudioResumeStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val edition = "e".repeat(64)
    private val audio = "a".repeat(64)
    private val store = AttachedAudioResumeStore(context)

    @After fun cleanUp() = store.clear(edition)

    @Test fun `restores only the exact confirmed checkpoint`() {
        val receipt = AttachedAudioResumeStore.Receipt(edition, audio, "track-7", 57_700, 3_600_000)
        store.save(receipt)

        assertEquals(receipt, store.load(edition, 57_700))
        assertNull(store.load(edition, 57_701))
    }

    @Test fun `accepts a stored time only for the same verified audio track and duration`() {
        val receipt = AttachedAudioResumeStore.Receipt(edition, audio, "track-7", 57_700, 3_600_000)

        assertTrue(receipt.matches(edition, audio, "track-7", 3_600_000))
        assertFalse(receipt.matches(edition, "b".repeat(64), "track-7", 3_600_000))
        assertFalse(receipt.matches(edition, audio, "track-8", 3_600_000))
        assertFalse(receipt.matches(edition, audio, "track-7", 3_599_999))
    }

    @Test fun `ignores a malformed private receipt`() {
        context.getSharedPreferences("attached_audio_resume_v1", Context.MODE_PRIVATE).edit()
            .putString("edition:$edition:audio_sha256", audio)
            .putString("edition:$edition:track_id", "track-7")
            .putInt("edition:$edition:confirmed_offset", 57_700)
            .putLong("edition:$edition:position_ms", -1L)
            .commit()

        assertNull(store.load(edition, 57_700))
    }

    @Test fun `first checkpoint after clear is not suppressed by sentinel arithmetic`() {
        assertTrue(shouldCheckpointAttachedAudio(null, 25L, force = false, intervalMs = 2_000L))
        assertFalse(shouldCheckpointAttachedAudio(24L, 25L, force = false, intervalMs = 2_000L))
        assertTrue(shouldCheckpointAttachedAudio(24L, 2_024L, force = false, intervalMs = 2_000L))
    }
}
