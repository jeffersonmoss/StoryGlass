package com.storyglass.narration.chat

/**
 * Platform-free reducer for bounded single-utterance Ask dictation.
 *
 * The contract is deliberately narrow: one tap arms exactly one recognition, the next tap ends it,
 * and a non-blank final result submits exactly once. There is no path back into listening without a
 * fresh tap, so no continuous or automatically restarting recognition can be expressed here.
 */
enum class AskVoiceState {
    IDLE, REQUESTING_PERMISSION, STARTING, LISTENING, READY, FINALIZING, SUBMITTING, UNAVAILABLE
}

/** Recognizer failure classes, mapped from platform error codes by the speech adapter. */
enum class AskVoiceFailure { NO_MATCH, SPEECH_TIMEOUT, PERMISSION, NETWORK, BUSY, LANGUAGE_UNSUPPORTED, OTHER }

sealed interface AskVoiceEvent {
    data object BackgroundTap : AskVoiceEvent
    data object MicPressed : AskVoiceEvent
    data object PermissionGranted : AskVoiceEvent
    data class PermissionDenied(val permanent: Boolean) : AskVoiceEvent
    data object RecognizerReady : AskVoiceEvent
    data class Partial(val text: String) : AskVoiceEvent
    data class Final(val text: String) : AskVoiceEvent
    data class Failed(val code: AskVoiceFailure) : AskVoiceEvent
    data object Cancelled : AskVoiceEvent
    data object SubmitFinished : AskVoiceEvent
}

sealed interface AskVoiceEffect {
    data object RequestPermission : AskVoiceEffect
    data object StartListening : AskVoiceEffect
    data object StopListening : AskVoiceEffect
    data object CancelListening : AskVoiceEffect
    data object StartHaptic : AskVoiceEffect
    data object StopHaptic : AskVoiceEffect
    data class Submit(val text: String) : AskVoiceEffect
    data class Status(val message: String, val failure: Boolean) : AskVoiceEffect
}

object AskVoiceMessages {
    const val NOT_CAUGHT = "Didn't catch that"
    const val PERMISSION = "Microphone permission is needed to ask by voice"
    const val PERMISSION_SETTINGS = "Microphone permission is needed to ask by voice — enable it in Settings"
    const val NETWORK = "Voice input needs a connection"
    const val BUSY = "Voice input is busy — try again"
    const val LANGUAGE = "Voice input isn't available for this language"
    const val FAILED = "Voice input failed"
    const val UNAVAILABLE = "Voice input is unavailable on this device"
    const val TIMED_OUT = "Voice input timed out"
    const val BUSY_WITH_ANSWER = "Voice input waits until the current answer finishes"
}

data class AskVoiceEnvironment(
    val recognizerAvailable: Boolean,
    val permissionGranted: Boolean,
    val requestInFlight: Boolean
)

data class AskVoiceModel(
    val state: AskVoiceState = AskVoiceState.IDLE,
    val partial: String = "",
    val finalText: String = "",
    val stopRequested: Boolean = false
)

data class AskVoiceTransition(val model: AskVoiceModel, val effects: List<AskVoiceEffect> = emptyList())

object AskVoiceMachine {

    fun reduce(model: AskVoiceModel, event: AskVoiceEvent, environment: AskVoiceEnvironment): AskVoiceTransition =
        when (event) {
            AskVoiceEvent.BackgroundTap, AskVoiceEvent.MicPressed -> tap(model, environment)
            AskVoiceEvent.PermissionGranted -> permissionGranted(model)
            is AskVoiceEvent.PermissionDenied -> AskVoiceTransition(
                AskVoiceModel(),
                listOf(AskVoiceEffect.Status(
                    if (event.permanent) AskVoiceMessages.PERMISSION_SETTINGS else AskVoiceMessages.PERMISSION, true
                ))
            )
            AskVoiceEvent.RecognizerReady -> recognizerReady(model)
            is AskVoiceEvent.Partial -> partial(model, event.text)
            is AskVoiceEvent.Final -> final(model, event.text)
            is AskVoiceEvent.Failed -> failed(model, event.code)
            AskVoiceEvent.Cancelled -> cancelled(model)
            AskVoiceEvent.SubmitFinished ->
                if (model.state == AskVoiceState.SUBMITTING) AskVoiceTransition(AskVoiceModel()) else stay(model)
        }

    private fun tap(model: AskVoiceModel, environment: AskVoiceEnvironment): AskVoiceTransition {
        if (!environment.recognizerAvailable) return AskVoiceTransition(
            model.copy(state = AskVoiceState.UNAVAILABLE, partial = "", stopRequested = false),
            listOf(AskVoiceEffect.Status(AskVoiceMessages.UNAVAILABLE, true))
        )
        if (model.state == AskVoiceState.UNAVAILABLE) return AskVoiceTransition(
            model, listOf(AskVoiceEffect.Status(AskVoiceMessages.UNAVAILABLE, true))
        )
        return when (model.state) {
            AskVoiceState.IDLE ->
                if (environment.requestInFlight) stay(model)
                else if (environment.permissionGranted) AskVoiceTransition(
                    model.copy(state = AskVoiceState.STARTING, partial = "", stopRequested = false),
                    listOf(AskVoiceEffect.StartListening, AskVoiceEffect.StartHaptic)
                ) else AskVoiceTransition(
                    model.copy(state = AskVoiceState.REQUESTING_PERMISSION, partial = "", stopRequested = false),
                    listOf(AskVoiceEffect.RequestPermission)
                )
            // A second tap before the recognizer is ready defers the stop instead of dropping it.
            AskVoiceState.STARTING -> AskVoiceTransition(model.copy(stopRequested = true))
            AskVoiceState.LISTENING -> AskVoiceTransition(
                model.copy(state = AskVoiceState.FINALIZING, stopRequested = true),
                listOf(AskVoiceEffect.StopListening, AskVoiceEffect.StopHaptic)
            )
            AskVoiceState.READY -> AskVoiceTransition(
                AskVoiceModel(state = AskVoiceState.SUBMITTING),
                listOf(AskVoiceEffect.Submit(model.finalText))
            )
            AskVoiceState.REQUESTING_PERMISSION, AskVoiceState.FINALIZING, AskVoiceState.SUBMITTING -> stay(model)
            AskVoiceState.UNAVAILABLE -> stay(model)
        }
    }

    private fun permissionGranted(model: AskVoiceModel): AskVoiceTransition =
        if (model.state == AskVoiceState.REQUESTING_PERMISSION) AskVoiceTransition(
            model.copy(state = AskVoiceState.STARTING, partial = "", stopRequested = false),
            listOf(AskVoiceEffect.StartListening, AskVoiceEffect.StartHaptic)
        ) else stay(model)

    private fun recognizerReady(model: AskVoiceModel): AskVoiceTransition = when {
        model.state != AskVoiceState.STARTING -> stay(model)
        model.stopRequested -> AskVoiceTransition(
            model.copy(state = AskVoiceState.FINALIZING),
            listOf(AskVoiceEffect.StopListening, AskVoiceEffect.StopHaptic)
        )
        else -> AskVoiceTransition(model.copy(state = AskVoiceState.LISTENING))
    }

    private fun partial(model: AskVoiceModel, text: String): AskVoiceTransition =
        if (model.state == AskVoiceState.LISTENING || model.state == AskVoiceState.STARTING)
            AskVoiceTransition(model.copy(partial = text))
        else stay(model)

    private fun final(model: AskVoiceModel, text: String): AskVoiceTransition {
        if (model.state !in RECOGNIZING) return stay(model)
        val haptic = if (model.state == AskVoiceState.FINALIZING) emptyList() else listOf(AskVoiceEffect.StopHaptic)
        val recognized = text.trim()
        if (recognized.isBlank()) return AskVoiceTransition(
            AskVoiceModel(), haptic + AskVoiceEffect.Status(AskVoiceMessages.NOT_CAUGHT, false)
        )
        return if (model.state == AskVoiceState.FINALIZING) {
            AskVoiceTransition(
                AskVoiceModel(state = AskVoiceState.SUBMITTING), haptic + AskVoiceEffect.Submit(recognized)
            )
        } else {
            // Natural silence may finish Android recognition before the user's second tap. Hold
            // that final locally; only the explicit second tap is allowed to submit it.
            AskVoiceTransition(
                AskVoiceModel(state = AskVoiceState.READY, finalText = recognized),
                haptic + AskVoiceEffect.Status("Tap again to send", false)
            )
        }
    }

    private fun failed(model: AskVoiceModel, code: AskVoiceFailure): AskVoiceTransition {
        if (model.state !in RECOGNIZING && model.state != AskVoiceState.REQUESTING_PERMISSION) return stay(model)
        val benign = code == AskVoiceFailure.NO_MATCH || code == AskVoiceFailure.SPEECH_TIMEOUT
        return AskVoiceTransition(
            AskVoiceModel(),
            listOf(AskVoiceEffect.CancelListening, AskVoiceEffect.StopHaptic, AskVoiceEffect.Status(message(code), !benign))
        )
    }

    private fun cancelled(model: AskVoiceModel): AskVoiceTransition =
        if (model.state in RECOGNIZING || model.state == AskVoiceState.REQUESTING_PERMISSION ||
            model.state == AskVoiceState.READY) AskVoiceTransition(
            AskVoiceModel(), listOf(AskVoiceEffect.CancelListening, AskVoiceEffect.StopHaptic)
        ) else stay(model)

    fun message(code: AskVoiceFailure): String = when (code) {
        AskVoiceFailure.NO_MATCH, AskVoiceFailure.SPEECH_TIMEOUT -> AskVoiceMessages.NOT_CAUGHT
        AskVoiceFailure.PERMISSION -> AskVoiceMessages.PERMISSION
        AskVoiceFailure.NETWORK -> AskVoiceMessages.NETWORK
        AskVoiceFailure.BUSY -> AskVoiceMessages.BUSY
        AskVoiceFailure.LANGUAGE_UNSUPPORTED -> AskVoiceMessages.LANGUAGE
        AskVoiceFailure.OTHER -> AskVoiceMessages.FAILED
    }

    private fun stay(model: AskVoiceModel) = AskVoiceTransition(model)

    private val RECOGNIZING = setOf(AskVoiceState.STARTING, AskVoiceState.LISTENING, AskVoiceState.FINALIZING)
}
