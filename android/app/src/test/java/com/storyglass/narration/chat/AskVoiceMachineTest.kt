package com.storyglass.narration.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskVoiceMachineTest {
    private val ready = AskVoiceEnvironment(recognizerAvailable = true, permissionGranted = true, requestInFlight = false)
    private val unpermitted = ready.copy(permissionGranted = false)

    private fun reduce(model: AskVoiceModel, event: AskVoiceEvent, environment: AskVoiceEnvironment = ready) =
        AskVoiceMachine.reduce(model, event, environment)

    private fun listening(environment: AskVoiceEnvironment = ready): AskVoiceModel {
        val started = reduce(AskVoiceModel(), AskVoiceEvent.BackgroundTap, environment)
        return reduce(started.model, AskVoiceEvent.RecognizerReady, environment).model
    }

    @Test fun `granted permission starts one recognition with start haptic`() {
        val transition = reduce(AskVoiceModel(), AskVoiceEvent.BackgroundTap)
        assertEquals(AskVoiceState.STARTING, transition.model.state)
        assertEquals(listOf(AskVoiceEffect.StartListening, AskVoiceEffect.StartHaptic), transition.effects)
    }

    @Test fun `missing permission requests it instead of listening`() {
        val transition = reduce(AskVoiceModel(), AskVoiceEvent.MicPressed, unpermitted)
        assertEquals(AskVoiceState.REQUESTING_PERMISSION, transition.model.state)
        assertEquals(listOf(AskVoiceEffect.RequestPermission), transition.effects)
    }

    @Test fun `permission grant then starts, denial explains and permanent denial points to settings`() {
        val requesting = reduce(AskVoiceModel(), AskVoiceEvent.MicPressed, unpermitted).model
        val granted = reduce(requesting, AskVoiceEvent.PermissionGranted)
        assertEquals(AskVoiceState.STARTING, granted.model.state)
        assertTrue(granted.effects.contains(AskVoiceEffect.StartListening))

        val denied = reduce(requesting, AskVoiceEvent.PermissionDenied(permanent = false), unpermitted)
        assertEquals(AskVoiceState.IDLE, denied.model.state)
        assertEquals(listOf(AskVoiceEffect.Status(AskVoiceMessages.PERMISSION, true)), denied.effects)

        val permanent = reduce(requesting, AskVoiceEvent.PermissionDenied(permanent = true), unpermitted)
        assertEquals(listOf(AskVoiceEffect.Status(AskVoiceMessages.PERMISSION_SETTINGS, true)), permanent.effects)
        assertTrue(AskVoiceMessages.PERMISSION_SETTINGS.contains("Settings"))
    }

    @Test fun `second tap while starting defers the stop until the recognizer is ready`() {
        val starting = reduce(AskVoiceModel(), AskVoiceEvent.BackgroundTap).model
        val tappedAgain = reduce(starting, AskVoiceEvent.BackgroundTap)
        assertEquals(AskVoiceState.STARTING, tappedAgain.model.state)
        assertTrue(tappedAgain.model.stopRequested)
        assertTrue(tappedAgain.effects.isEmpty())

        val readyNow = reduce(tappedAgain.model, AskVoiceEvent.RecognizerReady)
        assertEquals(AskVoiceState.FINALIZING, readyNow.model.state)
        assertEquals(listOf(AskVoiceEffect.StopListening, AskVoiceEffect.StopHaptic), readyNow.effects)
    }

    @Test fun `listening tap stops and one nonblank final submits exactly once`() {
        val stopping = reduce(listening(), AskVoiceEvent.BackgroundTap)
        assertEquals(AskVoiceState.FINALIZING, stopping.model.state)
        assertEquals(listOf(AskVoiceEffect.StopListening, AskVoiceEffect.StopHaptic), stopping.effects)

        val submitted = reduce(stopping.model, AskVoiceEvent.Final("  who is the narrator  "))
        assertEquals(AskVoiceState.SUBMITTING, submitted.model.state)
        assertEquals(listOf(AskVoiceEffect.Submit("who is the narrator")), submitted.effects)

        val repeated = reduce(submitted.model, AskVoiceEvent.Final("who is the narrator"))
        assertEquals(AskVoiceState.SUBMITTING, repeated.model.state)
        assertTrue(repeated.effects.isEmpty())
    }

    @Test fun `partials preview only and never submit`() {
        val previewed = reduce(listening(), AskVoiceEvent.Partial("who is"))
        assertEquals("who is", previewed.model.partial)
        assertEquals(AskVoiceState.LISTENING, previewed.model.state)
        assertTrue(previewed.effects.isEmpty())
        assertFalse(previewed.effects.any { it is AskVoiceEffect.Submit })
    }

    @Test fun `blank final and no match never submit`() {
        val blank = reduce(listening(), AskVoiceEvent.Final("   "))
        assertEquals(AskVoiceState.IDLE, blank.model.state)
        assertFalse(blank.effects.any { it is AskVoiceEffect.Submit })
        assertTrue(blank.effects.contains(AskVoiceEffect.Status(AskVoiceMessages.NOT_CAUGHT, false)))

        val noMatch = reduce(listening(), AskVoiceEvent.Failed(AskVoiceFailure.NO_MATCH))
        assertEquals(AskVoiceState.IDLE, noMatch.model.state)
        assertFalse(noMatch.effects.any { it is AskVoiceEffect.Submit })
        assertTrue(noMatch.effects.contains(AskVoiceEffect.Status(AskVoiceMessages.NOT_CAUGHT, false)))

        val timeout = reduce(listening(), AskVoiceEvent.Failed(AskVoiceFailure.SPEECH_TIMEOUT))
        assertTrue(timeout.effects.contains(AskVoiceEffect.Status(AskVoiceMessages.NOT_CAUGHT, false)))
    }

    @Test fun `failures map to their own message and stay non-submitting`() {
        listOf(
            AskVoiceFailure.PERMISSION to AskVoiceMessages.PERMISSION,
            AskVoiceFailure.NETWORK to AskVoiceMessages.NETWORK,
            AskVoiceFailure.BUSY to AskVoiceMessages.BUSY,
            AskVoiceFailure.LANGUAGE_UNSUPPORTED to AskVoiceMessages.LANGUAGE,
            AskVoiceFailure.OTHER to AskVoiceMessages.FAILED
        ).forEach { (code, message) ->
            val failed = reduce(listening(), AskVoiceEvent.Failed(code))
            assertEquals(AskVoiceState.IDLE, failed.model.state)
            assertTrue("Missing $message", failed.effects.contains(AskVoiceEffect.Status(message, true)))
            assertTrue(failed.effects.contains(AskVoiceEffect.CancelListening))
            assertFalse(failed.effects.any { it is AskVoiceEffect.Submit })
        }
    }

    @Test fun `cancellation discards partials and releases the recognizer`() {
        val previewing = reduce(listening(), AskVoiceEvent.Partial("half a question")).model
        val cancelled = reduce(previewing, AskVoiceEvent.Cancelled)
        assertEquals(AskVoiceState.IDLE, cancelled.model.state)
        assertEquals("", cancelled.model.partial)
        assertTrue(cancelled.effects.contains(AskVoiceEffect.CancelListening))
        assertFalse(cancelled.effects.any { it is AskVoiceEffect.Submit })
    }

    @Test fun `a model request in flight ignores voice taps`() {
        val busy = ready.copy(requestInFlight = true)
        val transition = reduce(AskVoiceModel(), AskVoiceEvent.BackgroundTap, busy)
        assertEquals(AskVoiceState.IDLE, transition.model.state)
        assertTrue(transition.effects.isEmpty())
    }

    @Test fun `submit completion returns to idle without restarting listening`() {
        val naturallyFinished = reduce(listening(), AskVoiceEvent.Final("why does she wait"))
        assertEquals(AskVoiceState.READY, naturallyFinished.model.state)
        assertFalse(naturallyFinished.effects.any { it is AskVoiceEffect.Submit })

        val sendTap = reduce(naturallyFinished.model, AskVoiceEvent.BackgroundTap)
        assertEquals(listOf(AskVoiceEffect.Submit("why does she wait")), sendTap.effects)
        val submitting = sendTap.model
        val ignoredTap = reduce(submitting, AskVoiceEvent.BackgroundTap)
        assertEquals(AskVoiceState.SUBMITTING, ignoredTap.model.state)
        assertTrue(ignoredTap.effects.isEmpty())

        val finished = reduce(submitting, AskVoiceEvent.SubmitFinished)
        assertEquals(AskVoiceState.IDLE, finished.model.state)
        assertTrue(finished.effects.isEmpty())
    }

    @Test fun `an unavailable recognizer stays unavailable with a useful status`() {
        val absent = ready.copy(recognizerAvailable = false)
        val first = reduce(AskVoiceModel(), AskVoiceEvent.MicPressed, absent)
        assertEquals(AskVoiceState.UNAVAILABLE, first.model.state)
        assertEquals(listOf(AskVoiceEffect.Status(AskVoiceMessages.UNAVAILABLE, true)), first.effects)

        val again = reduce(first.model, AskVoiceEvent.BackgroundTap, absent)
        assertEquals(AskVoiceState.UNAVAILABLE, again.model.state)
        assertFalse(again.effects.any { it is AskVoiceEffect.StartListening })
    }

    @Test fun `no event returns to listening without a fresh tap`() {
        val readyToSend = reduce(listening(), AskVoiceEvent.Final("done")).model
        assertEquals(AskVoiceState.READY, readyToSend.state)
        val submitted = reduce(readyToSend, AskVoiceEvent.BackgroundTap).model
        val afterFinish = reduce(submitted, AskVoiceEvent.SubmitFinished).model
        listOf(
            AskVoiceEvent.RecognizerReady,
            AskVoiceEvent.Partial("stray"),
            AskVoiceEvent.Final("stray"),
            AskVoiceEvent.Cancelled,
            AskVoiceEvent.SubmitFinished
        ).forEach { event ->
            val transition = reduce(afterFinish, event)
            assertEquals("$event restarted listening", AskVoiceState.IDLE, transition.model.state)
            assertFalse(transition.effects.contains(AskVoiceEffect.StartListening))
        }
    }
}
