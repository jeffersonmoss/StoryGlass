package com.storyglass.narration.playback

/** Coalesces an identical activation while its background preparation is running. */
internal class ActivationRequestGate<T : Any> {
    private var inFlight: Pair<T, Long>? = null

    fun isInFlight(request: T, generation: Long): Boolean =
        inFlight == (request to generation)

    /** A different request or generation supersedes the prior background preparation. */
    fun begin(request: T, generation: Long) {
        inFlight = request to generation
    }

    /** Keeps [request] pending, allowing a later prerequisite-ready retry. */
    fun finish(request: T, generation: Long) {
        if (inFlight == (request to generation)) inFlight = null
    }

    fun complete(request: T, generation: Long) {
        finish(request, generation)
    }

    fun clear() {
        inFlight = null
    }
}
