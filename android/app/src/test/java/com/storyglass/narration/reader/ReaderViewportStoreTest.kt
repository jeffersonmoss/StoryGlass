package com.storyglass.narration.reader

import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderViewportStoreTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val preferences get() = context.getSharedPreferences(ReaderViewportStore.PREFERENCES_NAME, 0)

    @Before fun clearBefore() {
        clearPreferences()
    }

    @After fun clearAfter() {
        clearPreferences()
    }

    private fun clearPreferences() {
        preferences.edit().clear().commit()
    }

    @Test fun freshStoreInstanceReloadsSnapshotAndEditionLengthGuardsIt() {
        val anchor = anchor(visibleCanonicalOffset = 420)
        assertTrue(ReaderViewportStore(context).save("book-one", 1_000, anchor))

        assertEquals(anchor, ReaderViewportStore(context).load("book-one", 1_000))
        assertNull(ReaderViewportStore(context).load("book-one", 999))
    }

    @Test fun snapshotsRemainIndependentPerBookAndClearRemovesOnlyOne() {
        val first = anchor(visibleCanonicalOffset = 120)
        val second = anchor(visibleCanonicalOffset = 880)
        val store = ReaderViewportStore(context)
        assertTrue(store.save("book-one", 1_000, first))
        assertTrue(store.save("book-two", 1_000, second))

        assertEquals(first, store.load("book-one", 1_000))
        assertEquals(second, store.load("book-two", 1_000))
        store.clear("book-one")
        assertNull(store.load("book-one", 1_000))
        assertEquals(second, store.load("book-two", 1_000))
    }

    @Test fun malformedAndOutOfRangeSnapshotsAreDiscarded() {
        preferences.edit()
            .putString("book:malformed", "v1|1000|0|0|not-an-offset|0.0|100|100|1.0|1.0|0")
            .putString("book:out-of-range", "v1|1000|1001|0|0|0.0|100|100|1.0|1.0|0")
            .apply()
        val store = ReaderViewportStore(context)

        assertNull(store.load("malformed", 1_000))
        assertNull(store.load("out-of-range", 1_000))
        assertFalse(store.save("invalid", 1_000, anchor(visibleCanonicalOffset = 1_001)))
        assertNull(store.load("invalid", 1_000))
        assertNull(store.load("", 1_000))
        assertNull(store.load("book-one", 0))
    }

    @Test fun savedFollowingGeometryCannotOverrideALaterListeningPosition() {
        val store = ReaderViewportStore(context)
        val oldScreen = anchor(120).copy(followSuspended = false)
        store.save("book-one", 1_000, oldScreen)
        assertNull(store.loadForReading("book-one", 1_000, manualReading = false))
        assertEquals(oldScreen, store.loadForReading("book-one", 1_000, manualReading = true))
    }

    private fun anchor(visibleCanonicalOffset: Int) = ReaderViewportAnchor(
        paragraphStart = 400,
        paragraphScrollOffsetPx = 32,
        visibleCanonicalOffset = visibleCanonicalOffset,
        visibleLineTopPx = 88.5f,
        viewportWidthPx = 720,
        textScalePercent = 115,
        density = 2.75f,
        fontScale = 1f,
        followSuspended = true
    )
}
