package com.storyglass.narration.chat

import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PendingAskStoreTest {
    @Test fun encryptedEnvelopeRoundTripsAndTransitionsFailClosed() {
        val dir = createTempDir(prefix = "pending-ask-")
        val store = PendingAskStore(dir) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        val value = envelope()
        store.create(value)
        val bytes = File(dir, "${value.jobId}.ask").readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains(value.prompt))
        assertEquals(value, store.load(value.jobId))
        assertEquals(PendingAskState.DISPATCHING, store.transition(value.jobId, PendingAskState.READY, PendingAskState.DISPATCHING)?.state)
        assertNull(store.transition(value.jobId, PendingAskState.READY, PendingAskState.CANCELLED))
        assertEquals(PendingAskState.INDETERMINATE, store.transition(value.jobId, PendingAskState.DISPATCHING, PendingAskState.INDETERMINATE)?.state)
        dir.deleteRecursively()
    }
    private fun envelope() = PendingAskEnvelope("a".repeat(32), "generated question", "generated-book", "builtin-openrouter",
        SpoilerMode.OFF, 1, 4, 10, PendingAskState.READY)
}
