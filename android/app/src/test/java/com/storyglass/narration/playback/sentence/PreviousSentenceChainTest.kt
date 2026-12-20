package com.storyglass.narration.playback.sentence

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviousSentenceChainTest {
    @Test fun `first press uses current start and four-second repeats chain strictly earlier`() {
        val index = SentenceBoundaryIndex("One. Two now. Three here.")
        val chain = PreviousSentenceChain()
        assertEquals(5, chain.target(index, 9, 10_000))
        assertEquals(0, chain.target(index, 5, 14_000))
        assertEquals(14, chain.target(index, 20, 18_001))
    }
}
