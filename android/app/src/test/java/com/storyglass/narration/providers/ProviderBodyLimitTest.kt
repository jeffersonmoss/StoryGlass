package com.storyglass.narration.providers

import org.junit.Assert.*
import org.junit.Test

class ProviderBodyLimitTest {
    @Test fun limitAppliesAfterDecodingTransportAndNeverReturnsPartialData() {
        val body = ByteArray(8193) { it.toByte() }
        assertArrayEquals(body, body.inputStream().readProviderBody(8193))
        val failure = assertThrows(ProviderPipelineException::class.java) {
            body.inputStream().readProviderBody(8192)
        }
        assertEquals(ProviderFailureKind.TOO_LARGE, failure.kind)
    }
}
