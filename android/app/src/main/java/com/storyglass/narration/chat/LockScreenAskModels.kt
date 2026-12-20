package com.storyglass.narration.chat

enum class PendingAskState { READY, DISPATCHING, SUCCEEDED, FINAL_FAILURE, CANCELLED, INDETERMINATE }

data class PendingAskEnvelope(
    val jobId: String,
    val prompt: String,
    val bookId: String,
    val modelStableId: String,
    val spoilerMode: SpoilerMode,
    val capturedRevealSequence: Int,
    val canonicalOffset: Int,
    val createdAtEpochMs: Long,
    val state: PendingAskState
) {
    init {
        require(jobId.matches(Regex("[0-9a-f]{32}")))
        require(prompt.isNotBlank() && prompt.length <= 1_000)
        require(bookId.isNotBlank() && modelStableId.isNotBlank())
        require(capturedRevealSequence >= 0 && canonicalOffset >= 0)
    }
}

object LockScreenAskRetention {
    const val READY_MS = 15 * 60 * 1000L
    const val FAILURE_MS = 24 * 60 * 60 * 1000L
}
