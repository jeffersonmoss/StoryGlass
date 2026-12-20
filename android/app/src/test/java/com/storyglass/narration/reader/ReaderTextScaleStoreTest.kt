package com.storyglass.narration.reader

import androidx.test.core.app.ApplicationProvider
import org.junit.*
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderTextScaleStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    @Before fun clear() { context.getSharedPreferences("reader_presentation", 0).edit().clear().commit() }
    @Test fun `scale persists globally in exact seven steps and lower tie migration`() {
        val store = ReaderTextScaleStore(context)
        assertEquals(100, store.load())
        assertEquals(115, store.step(100, 1))
        assertEquals(115, ReaderTextScaleStore(context).load())
        assertEquals(75, store.save(-10)); assertEquals(200, store.save(900))
        assertEquals(75, store.save(80))
    }
    @Test fun `pinch requires two pointers and respects touch exploration`() {
        val store = ReaderTextScaleStore(context)
        assertEquals(100, store.pinchOnRelease(100, 1.5f, 1, false))
        assertEquals(100, store.pinchOnRelease(100, 1.5f, 2, true))
        assertEquals(115, store.pinchOnRelease(100, 1.5f, 2, false))
        assertEquals(85, store.pinchOnRelease(100, .926f, 2, false))
    }
}
