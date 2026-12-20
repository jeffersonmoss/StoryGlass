package com.storyglass.narration.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class PocketUtteranceCompletionTest {
    @Test fun staleOldErrorCannotFinishANewerAnswer() {
        val completion = PocketUtteranceCompletion()
        var completed = 0
        completion.arm(setOf("old-0"), "old-0") { completed++ }
        completion.arm(setOf("new-0", "new-1"), "new-1") { completed++ }

        assertNull(completion.take("old-0", terminalOnly = false))
        assertNull(completion.take("new-0", terminalOnly = true))
        assertNotNull(completion.take("new-1", terminalOnly = true)?.also { it() })
        assertEquals(1, completed)
    }
}
