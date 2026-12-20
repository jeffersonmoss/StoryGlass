package com.storyglass.narration.voice.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudNarrationCostTest {
    @Test fun `only reported usage with matching rate is estimated`() {
        val estimated = CloudNarrationCosting.estimate(ProviderReportedUsage(1_000_000, 1_000_000), GeminiNarrationContract.RATE_VERSION)
        assertEquals("10.50", (estimated as CloudNarrationCost.Estimated).usd.toPlainString())
        assertTrue(CloudNarrationCosting.estimate(null, GeminiNarrationContract.RATE_VERSION) is CloudNarrationCost.Unavailable)
        assertTrue(CloudNarrationCosting.estimate(ProviderReportedUsage(1, 1), "stale") is CloudNarrationCost.Unavailable)
        assertTrue(CloudNarrationCost.CacheHitNoNewRequest is CloudNarrationCost.CacheHitNoNewRequest)
    }
}
