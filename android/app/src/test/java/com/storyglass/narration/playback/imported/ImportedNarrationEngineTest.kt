package com.storyglass.narration.playback.imported

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedNarrationEngineTest {
    private val digest = "a".repeat(64)

    @Test fun currentRequestRequiresExactImmutableEpochAndIdentity() {
        val gate = SynthesisRequestGate(SynthesisEpoch(7, 0))
        val request = gate.begin(2, digest)
        assertTrue(gate.isCurrent(request))
        assertSame(request, gate.resolve(request.callbackId))
        assertFalse(gate.isCurrent(request.copy(requestSequence = request.requestSequence + 1)))
    }

    @Test fun staleCallbackCannotFinishOrClearNewerRequest() {
        val gate = SynthesisRequestGate(SynthesisEpoch(7, 0))
        val stale = gate.begin(0, digest)
        gate.advance(SynthesisEpoch(7, 1))
        val current = gate.begin(0, digest)
        assertFalse(gate.finishIfCurrent(stale))
        assertTrue(gate.isCurrent(current))
        assertSame(stale, gate.resolve(stale.callbackId))
        assertSame(current, gate.resolve(current.callbackId))
    }

    @Test fun cachePublicationFinishesOnlyCurrentRequest() {
        val gate = SynthesisRequestGate(SynthesisEpoch(11, 4))
        val cached = gate.begin(1, digest)
        assertTrue(gate.finishIfCurrent(cached))
        assertFalse(gate.isCurrent(cached))
        assertNull(gate.resolve(cached.callbackId))
    }

    @Test fun currentErrorFinishesExactRequestWhileStaleErrorDoesNot() {
        val gate = SynthesisRequestGate(SynthesisEpoch(3, 0))
        val stale = gate.begin(0, digest)
        gate.advance(SynthesisEpoch(3, 1))
        val current = gate.begin(1, digest)
        assertFalse(gate.finishIfCurrent(stale))
        assertTrue(gate.isCurrent(current))
        assertTrue(gate.finishIfCurrent(current))
        assertNull(gate.resolve(current.callbackId))
    }

    @Test fun voiceChangeEpochRejectsPriorCallbackIdentity() {
        val firstVoiceGate = SynthesisRequestGate(SynthesisEpoch(21, 0))
        val old = firstVoiceGate.begin(0, digest)
        firstVoiceGate.advance(SynthesisEpoch(21, 1))
        assertFalse(firstVoiceGate.isCurrent(old))
    }
}
