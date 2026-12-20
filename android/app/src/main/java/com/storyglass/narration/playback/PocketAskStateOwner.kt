package com.storyglass.narration.playback

import com.storyglass.narration.chat.SpoilerMode

data class FrozenPocketAsk(
    val operationId: Long,
    val bookId: String,
    val editionId: String,
    val sourceKind: String,
    val canonicalOffset: Int,
    val confirmedWordEnd: Int,
    val capturedRevealSequence: Int?,
    val modelStableId: String,
    val spoilerMode: SpoilerMode,
    val wasPlaying: Boolean,
    val userCommandRevision: Long,
    val seekSequence: Long
) {
    init {
        require(bookId.isNotBlank() && editionId.isNotBlank() && sourceKind.isNotBlank() && modelStableId.isNotBlank())
        require(canonicalOffset >= 0 && confirmedWordEnd >= canonicalOffset)
        require(capturedRevealSequence == null || capturedRevealSequence >= 0)
    }
}

enum class PocketAskPhase { IDLE, ARMING, STARTING, LISTENING, READY, FINALIZING, ANSWERING, SPEAKING }

data class PocketAskStatus(
    val phase: PocketAskPhase = PocketAskPhase.IDLE,
    val frozen: FrozenPocketAsk? = null,
    val partial: String = "",
    val finalText: String = "",
    val stopRequested: Boolean = false
)

/** Thread-safe state owner shared by MediaSession, recognizer, and provider callbacks. */
class PocketAskStateOwner {
    private var status = PocketAskStatus()

    @Synchronized fun snapshot(): PocketAskStatus = status

    @Synchronized fun begin(frozen: FrozenPocketAsk): Boolean {
        if (status.phase != PocketAskPhase.IDLE) return false
        status = PocketAskStatus(PocketAskPhase.ARMING, frozen)
        return true
    }

    @Synchronized fun startRecognition(operationId: Long, revealSequence: Int): Boolean = update(operationId) {
        if (phase != PocketAskPhase.ARMING) return@update null
        copy(
            phase = PocketAskPhase.STARTING,
            frozen = requireNotNull(frozen).copy(capturedRevealSequence = revealSequence)
        )
    }

    @Synchronized fun recognizerReady(operationId: Long): PocketAskPhase? {
        var next: PocketAskPhase? = null
        update(operationId) {
            if (phase != PocketAskPhase.STARTING) return@update null
            next = if (stopRequested) PocketAskPhase.FINALIZING else PocketAskPhase.LISTENING
            copy(phase = requireNotNull(next))
        }
        return next
    }

    @Synchronized fun partial(operationId: Long, text: String): Boolean = update(operationId) {
        if (phase !in setOf(PocketAskPhase.STARTING, PocketAskPhase.LISTENING)) return@update null
        copy(partial = text)
    }

    /** Returns true when recognition should be stopped, false when a held final should submit. */
    @Synchronized fun secondPress(operationId: Long): Boolean? {
        var shouldStop: Boolean? = null
        update(operationId) {
            when (phase) {
                PocketAskPhase.ARMING -> copy(stopRequested = true).also { shouldStop = true }
                PocketAskPhase.STARTING -> copy(stopRequested = true).also { shouldStop = true }
                PocketAskPhase.LISTENING -> copy(phase = PocketAskPhase.FINALIZING, stopRequested = true)
                    .also { shouldStop = true }
                PocketAskPhase.READY -> copy(phase = PocketAskPhase.ANSWERING).also { shouldStop = false }
                else -> null
            }
        }
        return shouldStop
    }

    /** Returns normalized text only when a final result is ready to submit now. */
    @Synchronized fun finalResult(operationId: Long, raw: String): String? {
        val text = raw.trim()
        var submit: String? = null
        update(operationId) {
            if (phase !in setOf(PocketAskPhase.STARTING, PocketAskPhase.LISTENING, PocketAskPhase.FINALIZING)) {
                return@update null
            }
            if (text.isBlank()) return@update null
            if (phase == PocketAskPhase.FINALIZING || stopRequested) {
                submit = text
                copy(phase = PocketAskPhase.ANSWERING, partial = text, finalText = text)
            } else {
                copy(phase = PocketAskPhase.READY, partial = text, finalText = text)
            }
        }
        return submit
    }

    @Synchronized fun heldFinal(operationId: Long): String? =
        status.takeIf { it.frozen?.operationId == operationId && it.phase == PocketAskPhase.ANSWERING }
            ?.finalText?.takeIf(String::isNotBlank)

    @Synchronized fun speaking(operationId: Long): Boolean = update(operationId) {
        if (phase != PocketAskPhase.ANSWERING) return@update null
        copy(phase = PocketAskPhase.SPEAKING)
    }

    @Synchronized fun owns(operationId: Long): Boolean =
        status.phase != PocketAskPhase.IDLE && status.frozen?.operationId == operationId

    @Synchronized fun clear(operationId: Long): FrozenPocketAsk? {
        if (status.frozen?.operationId != operationId) return null
        return status.frozen.also { status = PocketAskStatus() }
    }

    @Synchronized fun cancel(): FrozenPocketAsk? = status.frozen.also { status = PocketAskStatus() }

    private fun update(operationId: Long, transform: PocketAskStatus.() -> PocketAskStatus?): Boolean {
        if (status.frozen?.operationId != operationId) return false
        val next = status.transform() ?: return false
        status = next
        return true
    }
}

object PocketPlaybackStateKeys {
    const val ASK_PHASE = "pocket_ask_phase"
    const val CONFIRMED_WORD_END = "confirmed_word_end"
}
