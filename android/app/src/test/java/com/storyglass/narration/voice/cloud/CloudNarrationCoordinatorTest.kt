package com.storyglass.narration.voice.cloud

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CloudNarrationCoordinatorTest {
    @Test fun `consented fake makes one attempt then private cache hit`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = CloudNarrationCache(context).also { it.clear() }
        val consent = GeminiNarrationConsentStore(context).also { it.revoke(cache); it.grantGlobal(); it.confirmBook("generated") }
        var attempts = 0
        val transport = GeminiNarrationTransport { attempts++; GeminiTransportResult.Response(GeminiNarrationCodecTest.validResponse(byteArrayOf(1, 0, 2, 0))) }
        val coordinator = CloudNarrationCoordinator(consent, cache, transport)
        val chunk = GeneratedNarrationChunk.fixture("Generated only.")
        assertFalse((coordinator.prepare("generated", chunk, GeminiVoicePreset.NEUTRAL) as CloudNarrationOutcome.Ready).cacheHit)
        assertTrue((coordinator.prepare("generated", chunk, GeminiVoicePreset.NEUTRAL) as CloudNarrationOutcome.Ready).cacheHit)
        assertEquals(1, attempts)
    }
    @Test fun `production transport is disabled without retry`() {
        assertTrue(DisabledGeminiNarrationTransport.execute(byteArrayOf()) is GeminiTransportResult.Failure)
    }
}
