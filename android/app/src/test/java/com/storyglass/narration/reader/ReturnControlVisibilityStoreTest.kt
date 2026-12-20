package com.storyglass.narration.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReturnControlVisibilityStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun clear() {
        context.getSharedPreferences("reader_presentation", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun `visibility defaults per book and survives a new store instance`() {
        val first = ReturnControlVisibilityStore(context)
        assertFalse(first.load("book-a"))
        first.save("book-a", true)
        assertTrue(ReturnControlVisibilityStore(context).load("book-a"))
        assertFalse(ReturnControlVisibilityStore(context).load("book-b"))
        first.save("book-a", false)
        assertFalse(ReturnControlVisibilityStore(context).load("book-a"))
    }
}
