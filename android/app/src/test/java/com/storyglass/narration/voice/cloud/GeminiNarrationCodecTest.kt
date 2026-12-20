package com.storyglass.narration.voice.cloud

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeminiNarrationCodecTest {
    @Test fun `request pins model preset and exactly one generated chunk`() {
        val encoded = GeminiNarrationCodec.encode(GeneratedNarrationChunk.fixture("Generated sentence."), GeminiVoicePreset.WARM).toString(Charsets.UTF_8)
        assertTrue(encoded.contains(GeminiNarrationContract.MODEL)); assertTrue(encoded.contains("Generated sentence.")); assertTrue(encoded.contains("warmly"))
        assertFalse(encoded.contains("history", true)); assertFalse(encoded.contains("title", true))
    }
    @Test fun `strict single audio part and reported usage decode`() {
        val result = GeminiNarrationCodec.decode(validResponse(byteArrayOf(1, 2, 3, 4))).getOrThrow()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), result.pcm); assertEquals(7, result.usage.inputTokens)
        val malformed = validResponse(byteArrayOf(1, 2)).toString(Charsets.UTF_8).replace("\"inlineData\"", "\"text\"").toByteArray()
        assertTrue(GeminiNarrationCodec.decode(malformed).isFailure)
    }
    companion object {
        fun validResponse(pcm: ByteArray): ByteArray = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"inlineData":{"mimeType":"audio/L16;rate=24000;channels=1","data":"${Base64.getEncoder().encodeToString(pcm)}"}}]}}],"usageMetadata":{"promptTokenCount":7,"candidatesTokenCount":11}}""".toByteArray()
    }
}
