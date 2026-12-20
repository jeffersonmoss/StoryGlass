package com.storyglass.narration.chat

import org.junit.Assert.*
import org.junit.Test

class LockScreenAskWorkerTest {
    @Test fun sourceHasNoRetryFallbackCredentialOrLiveRuntime() {
        val source = java.io.File("src/main/java/com/storyglass/narration/chat/LockScreenAskWorker.kt").readText()
        assertFalse(source.contains("Result.retry"))
        assertFalse(source.contains("Result.failure"))
        assertFalse(source.contains("CredentialStore"))
        assertFalse(source.contains("LiveChatRuntimeFactory"))
        assertTrue(source.contains("PendingAskState.INDETERMINATE"))
        assertTrue(source.contains("successReceiptJobId = jobId"))
        assertTrue(source.contains("minOf(currentBoundary, envelope.capturedRevealSequence)"))
        assertTrue(source.contains("PendingAskState.READY, PendingAskState.CANCELLED"))
        assertTrue(source.contains("PendingAskState.DISPATCHING, PendingAskState.INDETERMINATE"))
        assertFalse(source.contains("PendingAskState.DISPATCHING, PendingAskState.CANCELLED"))
        assertTrue(source.contains("catch (_: CancellationException)"))
    }
}
