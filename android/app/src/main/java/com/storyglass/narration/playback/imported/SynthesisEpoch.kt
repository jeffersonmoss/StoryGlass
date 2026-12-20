package com.storyglass.narration.playback.imported

import java.util.concurrent.atomic.AtomicLong

data class SynthesisEpoch(val engineInstance: Long, val generation: Long) {
    init {
        require(engineInstance >= 0)
        require(generation >= 0)
    }
}

data class SynthesisRequestIdentity internal constructor(
    val epoch: SynthesisEpoch,
    val requestSequence: Long,
    val chunkIndex: Int,
    internal val cacheDigest: String,
    internal val partialToken: Long
) {
    internal val callbackId = "imported-request-${epoch.engineInstance}-${epoch.generation}-$requestSequence"
}

class SynthesisRequestGate(initialEpoch: SynthesisEpoch) {
    private var epoch = initialEpoch
    private var sequence = 0L
    private var current: SynthesisRequestIdentity? = null
    private val callbacks = mutableMapOf<String, SynthesisRequestIdentity>()

    @Synchronized fun advance(nextEpoch: SynthesisEpoch): SynthesisRequestIdentity? {
        require(nextEpoch.engineInstance == epoch.engineInstance)
        require(nextEpoch.generation >= epoch.generation)
        val previous = current
        epoch = nextEpoch
        current = null
        return previous
    }

    @Synchronized fun begin(chunkIndex: Int, cacheDigest: String): SynthesisRequestIdentity {
        require(chunkIndex >= 0)
        require(cacheDigest.matches(Regex("[0-9a-f]{64}")))
        val request = SynthesisRequestIdentity(epoch, ++sequence, chunkIndex, cacheDigest, nextPartialToken.incrementAndGet())
        current = request
        callbacks[request.callbackId] = request
        return request
    }

    @Synchronized fun resolve(callbackId: String?): SynthesisRequestIdentity? = callbacks[callbackId]

    @Synchronized fun isCurrent(request: SynthesisRequestIdentity): Boolean = current == request && epoch == request.epoch

    @Synchronized fun finishIfCurrent(request: SynthesisRequestIdentity): Boolean {
        if (!isCurrent(request)) return false
        current = null
        callbacks.remove(request.callbackId)
        return true
    }

    @Synchronized fun forget(request: SynthesisRequestIdentity) {
        callbacks.remove(request.callbackId, request)
    }

    companion object {
        private val nextPartialToken = AtomicLong()
    }
}
