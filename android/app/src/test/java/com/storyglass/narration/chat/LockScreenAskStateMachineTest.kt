package com.storyglass.narration.chat

import org.junit.Assert.*
import org.junit.Test

class LockScreenAskStateMachineTest {
    @Test fun productionAndBothProvidersStayHardOffWithBoundedRetention() {
        assertFalse(LockScreenAskActivation.SURFACE_ENABLED)
        assertFalse(LockScreenAskActivation.OPENROUTER_ENABLED)
        assertFalse(LockScreenAskActivation.GEMINI_ENABLED)
        assertEquals(900_000L, LockScreenAskRetention.READY_MS)
        assertEquals(86_400_000L, LockScreenAskRetention.FAILURE_MS)
        assertEquals(6, PendingAskState.entries.size)
    }
}
