package com.storyglass.narration.playback

import android.os.Bundle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AskCommandTest {
    @Test fun dispatchPayloadMustBeContentFree() {
        assertTrue(AskCommand.isContentFree(Bundle.EMPTY))
        val forbidden = Bundle().apply { putString("question", "synthetic secret") }
        assertFalse(AskCommand.isContentFree(forbidden))
        assertTrue(AskCommand.command.customExtras.isEmpty)
    }
}
