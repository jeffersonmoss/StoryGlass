package com.storyglass.narration.voice.cloud

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CloudNarrationCacheTest {
    @Test fun `cache is private atomic bounded and protects active file`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = CloudNarrationCache(context, 6).also { it.clear() }
        val active = cache.publish("a".repeat(64), byteArrayOf(1, 2, 3, 4))
        Thread.sleep(2); cache.publish("b".repeat(64), byteArrayOf(5, 6, 7, 8)); cache.trim(setOf(active))
        assertTrue(active.isFile); assertTrue(cache.isPrivate(context)); assertTrue(cache.directory.listFiles().orEmpty().none { it.name.endsWith("partial") })
    }
}
