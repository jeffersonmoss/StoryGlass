package com.storyglass.narration.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivationRequestGateTest {
    private data class Request(val id: Int)

    @Test fun identicalInFlightRequestIsCoalesced() {
        val gate = ActivationRequestGate<Request>()
        val restore = Request(1)

        gate.begin(restore, 1)
        assertTrue(gate.isInFlight(restore, 1))
        assertFalse(gate.isInFlight(restore, 2))
    }

    @Test fun staleCompletionCannotClearTheSameRequestAtANewerGeneration() {
        val gate = ActivationRequestGate<Request>()
        val restore = Request(1)

        gate.begin(restore, 1)
        gate.begin(restore, 2)
        gate.complete(restore, 1)

        assertTrue(gate.isInFlight(restore, 2))
    }

    @Test fun prerequisiteRetryRunsAfterTheFirstAttemptFinishes() {
        val gate = ActivationRequestGate<Request>()
        val generated = Request(1)

        gate.begin(generated, 1)
        gate.finish(generated, 1)

        assertFalse(gate.isInFlight(generated, 1))
        gate.begin(generated, 2)
        assertTrue(gate.isInFlight(generated, 2))
    }

    @Test fun aNewRequestSupersedesTheInFlightOneAndOldCompletionCannotClearIt() {
        val gate = ActivationRequestGate<Request>()
        val first = Request(1)
        val second = Request(2)

        gate.begin(first, 1)
        gate.begin(second, 2)
        gate.complete(first, 1)

        assertTrue(gate.isInFlight(second, 2))
        gate.finish(second, 2)
        assertFalse(gate.isInFlight(second, 2))
    }

    @Test fun completionClearsTheRequestForFutureUserActivation() {
        val gate = ActivationRequestGate<Request>()
        val restore = Request(1)

        gate.begin(restore, 1)
        gate.complete(restore, 1)

        assertFalse(gate.isInFlight(restore, 1))
    }
}
