package com.storyglass.narration.voice.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudAudioValidatorTest {
    private val usage = ProviderReportedUsage(1, 2)
    @Test fun `accepts non silent signed pcm and rejects malformed audio`() {
        assertTrue(CloudAudioValidator.validate(ValidatedCloudAudio(byteArrayOf(1, 0, -1, -1), usage)).isSuccess)
        assertTrue(CloudAudioValidator.validate(ValidatedCloudAudio(ByteArray(8), usage)).isFailure)
        assertTrue(CloudAudioValidator.validate(ValidatedCloudAudio(byteArrayOf(1), usage)).isFailure)
        assertTrue(CloudAudioValidator.validate(ValidatedCloudAudio("RIFFxxxx".toByteArray(), usage)).isFailure)
    }
}
