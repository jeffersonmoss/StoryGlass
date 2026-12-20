package com.storyglass.narration.voice.cloud

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeminiNarrationConsentStoreTest {
    @Test fun `global and per book consent are required and revoke clears cache`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = CloudNarrationCache(context).also { it.clear() }
        val consent = GeminiNarrationConsentStore(context).also { it.revoke(cache) }
        assertFalse(consent.allowed("generated-book")); consent.grantGlobal(); assertFalse(consent.allowed("generated-book"))
        consent.confirmBook("generated-book"); assertTrue(consent.allowed("generated-book")); assertTrue(consent.isPrivate(context))
        cache.publish("a".repeat(64), byteArrayOf(1, 2)); consent.revoke(cache)
        assertFalse(consent.allowed("generated-book")); assertNull(cache.get("a".repeat(64)))
    }
}
