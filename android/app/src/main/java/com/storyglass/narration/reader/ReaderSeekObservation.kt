package com.storyglass.narration.reader

/** Connecting/recreating a screen must not turn existing service state into a seek. */
internal class ReaderSeekObservation {
    private var lastSequence: Long? = null
    private var deferredNavigation = false
    private var suppressNextIncreaseAfterReadyReset = false
    private var sourceWasNotReady = false

    fun observe(sequence: Long, sourceReady: Boolean, navigationAllowed: Boolean = true): Boolean {
        if (!sourceReady) {
            sourceWasNotReady = true
            return false
        }
        val previous = lastSequence
        if (previous == null) {
            lastSequence = sequence
            sourceWasNotReady = false
            return false
        }
        if (sequence < previous) {
            // A ready source whose counter drops restarted in place. Its first
            // increment can be activation bookkeeping, not reader navigation.
            suppressNextIncreaseAfterReadyReset = !sourceWasNotReady
            sourceWasNotReady = false
            deferredNavigation = false
            lastSequence = sequence
            return false
        }
        sourceWasNotReady = false
        if (sequence == previous) {
            // Seeing the reset baseline settle makes its next increment an
            // ordinary command rather than startup bookkeeping.
            suppressNextIncreaseAfterReadyReset = false
            return false
        }
        if (!navigationAllowed) {
            // Room may publish the seek before it publishes the end of manual
            // read-ahead. Keep the sequence pending until that state catches up.
            deferredNavigation = true
            return false
        }
        lastSequence = sequence
        if (deferredNavigation) {
            deferredNavigation = false
            suppressNextIncreaseAfterReadyReset = false
            return true
        }
        if (suppressNextIncreaseAfterReadyReset) {
            suppressNextIncreaseAfterReadyReset = false
            return false
        }
        return true
    }
}
