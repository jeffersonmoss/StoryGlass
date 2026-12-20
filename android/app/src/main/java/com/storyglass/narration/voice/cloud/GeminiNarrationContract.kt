package com.storyglass.narration.voice.cloud

enum class GeminiVoicePreset(val instruction: String) {
    NEUTRAL("Read the supplied generated text neutrally and exactly."),
    WARM("Read the supplied generated text warmly and exactly."),
    DRAMATIC("Read the supplied generated text dramatically and exactly."),
    GENTLE("Read the supplied generated text gently and exactly.")
}

class GeneratedNarrationChunk private constructor(val text: String, val digest: String) {
    companion object {
        fun fixture(text: String): GeneratedNarrationChunk {
            require(text.isNotBlank() && text.length <= 3_000)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                .joinToString("") { "%02x".format(it) }
            return GeneratedNarrationChunk(text, digest)
        }
    }
}

data class ProviderReportedUsage(val inputTokens: Long, val outputTokens: Long)
data class ValidatedCloudAudio(val pcm: ByteArray, val usage: ProviderReportedUsage)

object GeminiNarrationContract {
    const val MODEL = "gemini-3.1-flash-tts-preview"
    const val CONSENT_VERSION = 1
    const val RATE_VERSION = "gemini-3.1-flash-tts-preview-rates-v1"
    const val SAMPLE_RATE_HZ = 24_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val MAX_AUDIO_BYTES = 8L * 1024L * 1024L
    const val MAX_DURATION_SECONDS = 180
}
