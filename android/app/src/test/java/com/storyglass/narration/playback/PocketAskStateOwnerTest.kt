package com.storyglass.narration.playback

import com.storyglass.narration.chat.SpoilerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketAskStateOwnerTest {
    @Test fun secondPressStopsOneCaptureAndSubmitsItsFinalOnce() {
        val owner = PocketAskStateOwner()
        assertTrue(owner.begin(frozen(7)))
        assertTrue(owner.startRecognition(7, revealSequence = 14))
        assertEquals(PocketAskPhase.LISTENING, owner.recognizerReady(7))
        assertEquals(true, owner.secondPress(7))
        assertEquals("Who opened it?", owner.finalResult(7, " Who opened it? "))
        assertEquals(PocketAskPhase.ANSWERING, owner.snapshot().phase)
        assertNull(owner.finalResult(7, "duplicate"))
    }

    @Test fun naturalFinalWaitsForExplicitSecondPress() {
        val owner = PocketAskStateOwner()
        owner.begin(frozen(8))
        owner.startRecognition(8, 3)
        owner.recognizerReady(8)
        assertNull(owner.finalResult(8, "What changed?"))
        assertEquals(PocketAskPhase.READY, owner.snapshot().phase)
        assertEquals(false, owner.secondPress(8))
        assertEquals("What changed?", owner.heldFinal(8))
    }

    @Test fun secondPressDuringArmingStopsRecognitionWhenItBecomesReady() {
        val owner = PocketAskStateOwner()
        owner.begin(frozen(9))

        assertEquals(true, owner.secondPress(9))
        assertTrue(owner.startRecognition(9, 1))
        assertEquals(PocketAskPhase.FINALIZING, owner.recognizerReady(9))
    }

    @Test fun cancellationInvalidatesLateRecognizerAndProviderCallbacks() {
        val owner = PocketAskStateOwner()
        owner.begin(frozen(9))
        owner.startRecognition(9, 1)
        assertEquals(9L, owner.cancel()?.operationId)
        assertFalse(owner.owns(9))
        assertNull(owner.recognizerReady(9))
        assertNull(owner.finalResult(9, "late"))
    }

    @Test fun oldRecognizerCannotMutateANewerOperation() {
        val owner = PocketAskStateOwner()
        owner.begin(frozen(10))
        owner.cancel()
        owner.begin(frozen(11))
        assertNull(owner.recognizerReady(10))
        assertFalse(owner.partial(10, "old partial"))
        assertEquals(PocketAskPhase.ARMING, owner.snapshot().phase)
        assertEquals(11L, owner.snapshot().frozen?.operationId)
    }

    @Test fun staleProviderCompletionCannotClearANewerOperation() {
        val owner = PocketAskStateOwner()
        owner.begin(frozen(12))
        owner.cancel()
        owner.begin(frozen(13))

        assertNull(owner.clear(12))
        assertEquals(PocketAskPhase.ARMING, owner.snapshot().phase)
        assertEquals(13L, owner.snapshot().frozen?.operationId)
    }

    private fun frozen(id: Long) = FrozenPocketAsk(
        operationId = id,
        bookId = "imported:edition",
        editionId = "edition",
        sourceKind = "ATTACHED_AUDIOBOOK",
        canonicalOffset = 100,
        confirmedWordEnd = 105,
        capturedRevealSequence = null,
        modelStableId = "builtin-openrouter",
        spoilerMode = SpoilerMode.OFF,
        wasPlaying = true,
        userCommandRevision = 4,
        seekSequence = 2
    )
}
