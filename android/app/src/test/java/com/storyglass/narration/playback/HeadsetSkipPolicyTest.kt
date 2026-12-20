package com.storyglass.narration.playback

import org.junit.Assert.*
import org.junit.Test

class HeadsetSkipPolicyTest {
    private val text = (0..100).joinToString("\n\n") { "word$it," }
    private fun start(n: Int) = text.indexOf("word$n,")
    private val back = HeadsetSkipPolicy.BACK
    private val forward = HeadsetSkipPolicy.FORWARD

    @Test fun directionsRoundTripWithFiveWordsOfOverlap() {
        val after = back.target(text, start(65) + 2)!!
        assertEquals(start(40), after)
        assertEquals(start(60), forward.target(text, after))
        assertEquals(start(15), back.target(text, after))
        assertEquals(start(85), forward.target(text, start(65)))
        assertEquals(start(65), back.target(text, start(90) - 1))
    }

    @Test fun punctuationLineBreaksAndNonBmpLettersDoNotAddSteps() {
        val line = "we’re\twell-known  — ‘ 𝒜bc, cafe\u0301!! 42.\n"
        val story = line.repeat(8)
        assertEquals(2 * line.length, back.target(story, 7 * line.length))
        assertEquals(6 * line.length, forward.target(story, 2 * line.length))
    }

    @Test fun clampOnlyAtBookEdgesAndBoundMissingTiming() {
        assertEquals(0, back.target(text, start(2)))
        assertEquals(text.length, forward.target(text, start(95)))
        val huge = "X".repeat(20000)
        assertNull(back.target(huge, 9000))
        assertNull(forward.target(huge, 9000))
        assertEquals(-10000L, back.fallbackMs)
        assertEquals(8000L, forward.fallbackMs)
        assertTrue(back.acceptsAudioDelta(-8200L))
        assertTrue(forward.acceptsAudioDelta(7100L))
        assertFalse(back.acceptsAudioDelta(1200L))
        assertFalse(forward.acceptsAudioDelta(-1200L))
        assertFalse(back.acceptsAudioDelta(0L))
        assertFalse(back.acceptsAudioDelta(-30000L))
        assertFalse(forward.acceptsAudioDelta(90000L))
    }
}
