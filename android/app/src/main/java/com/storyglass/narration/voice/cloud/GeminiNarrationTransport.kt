package com.storyglass.narration.voice.cloud

sealed interface GeminiTransportResult {
    data class Response(val body: ByteArray) : GeminiTransportResult
    data class Failure(val kind: CloudNarrationFailure) : GeminiTransportResult
}

fun interface GeminiNarrationTransport { fun execute(requestBody: ByteArray): GeminiTransportResult }

object DisabledGeminiNarrationTransport : GeminiNarrationTransport {
    override fun execute(requestBody: ByteArray) = GeminiTransportResult.Failure(CloudNarrationFailure.PRODUCTION_DISABLED)
}

enum class CloudNarrationFailure {
    PRODUCTION_DISABLED, CONSENT_REQUIRED, MALFORMED_RESPONSE, INVALID_AUDIO, TRANSPORT_FAILED, CANCELLED, STALE
}
