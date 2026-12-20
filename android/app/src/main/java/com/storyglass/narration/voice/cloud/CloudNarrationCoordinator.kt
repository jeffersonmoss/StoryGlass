package com.storyglass.narration.voice.cloud

import java.security.MessageDigest

sealed interface CloudNarrationOutcome {
    data class Ready(val bytes: Int, val cost: CloudNarrationCost, val cacheHit: Boolean) : CloudNarrationOutcome
    data class Failed(val failure: CloudNarrationFailure, val cost: CloudNarrationCost) : CloudNarrationOutcome
}

class CloudNarrationCoordinator(
    private val consent: GeminiNarrationConsentStore,
    private val cache: CloudNarrationCache,
    private val transport: GeminiNarrationTransport = DisabledGeminiNarrationTransport
) {
    fun prepare(bookId: String, chunk: GeneratedNarrationChunk, preset: GeminiVoicePreset): CloudNarrationOutcome {
        if (!consent.allowed(bookId)) return CloudNarrationOutcome.Failed(CloudNarrationFailure.CONSENT_REQUIRED, CloudNarrationCost.Unavailable(false))
        val key = digest(listOf(GeminiNarrationContract.MODEL, chunk.digest, preset.name).joinToString("\n"))
        cache.get(key)?.let { return CloudNarrationOutcome.Ready(it.length().toInt(), CloudNarrationCost.CacheHitNoNewRequest, true) }
        val response = when (val result = transport.execute(GeminiNarrationCodec.encode(chunk, preset))) {
            is GeminiTransportResult.Failure -> return CloudNarrationOutcome.Failed(result.kind, CloudNarrationCost.Unavailable(result.kind != CloudNarrationFailure.PRODUCTION_DISABLED))
            is GeminiTransportResult.Response -> result.body
        }
        val decoded = GeminiNarrationCodec.decode(response).getOrElse {
            return CloudNarrationOutcome.Failed(CloudNarrationFailure.MALFORMED_RESPONSE, CloudNarrationCost.Unavailable(true))
        }
        val valid = CloudAudioValidator.validate(decoded).getOrElse {
            return CloudNarrationOutcome.Failed(CloudNarrationFailure.INVALID_AUDIO, CloudNarrationCost.Unavailable(true))
        }
        cache.publish(key, valid.pcm); cache.trim(setOf(cache.fileFor(key)))
        return CloudNarrationOutcome.Ready(valid.pcm.size, CloudNarrationCosting.estimate(valid.usage, GeminiNarrationContract.RATE_VERSION), false)
    }
    fun revoke() = consent.revoke(cache)
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
