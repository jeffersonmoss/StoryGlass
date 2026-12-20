package com.storyglass.narration.bundle

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.persistence.StoryGlassDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoryBundleRepositoryTest {
    @Test fun missingEditionCannotAcquireContextAndProductionTrustStaysEmpty() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        try {
            assertEquals(null, StoryBundleRepository(context, db.storyGlassDao()).validatedContext("imported:${"a".repeat(64)}"))
            assertEquals(0, ProductionTrustedSignerCatalog.records.size)
        } finally { db.close() }
    }
}
