package com.storyglass.narration.bundle

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AskAvailabilityTest {
    private lateinit var context: Context
    private lateinit var db: StoryGlassDatabase

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
    }
    @After fun close() = db.close()

    @Test fun bookOnlyCanAskInForegroundButNotBibleBoundedAndFreshIntegrityFailureCloses() = runBlocking {
        val text = "Generated readable text."
        val digest = Digests.sha256(text.toByteArray())
        val editionId = "a".repeat(64)
        val bookId = "imported:$editionId"
        val directory = context.noBackupFilesDir.resolve("ask-test").apply { mkdirs() }
        val canonical = directory.resolve("canonical.txt").apply { writeText(text) }
        val dao = db.storyGlassDao()
        dao.publishImportedEdition(BookEntity(bookId, "Generated", text.length, 0, 1, "generated"),
            ImportedEditionEntity(editionId, bookId, "b".repeat(64), digest, "profile", text.length, 1,
                directory.resolve("source.epub").absolutePath, canonical.absolutePath, 1))
        val authority = AskAvailabilityAuthority(context, dao)
        val bookOnly = authority.fresh(bookId)
        assertEquals(AskAvailabilityState.BOOK_ONLY, bookOnly.state)
        assertEquals(true, bookOnly.foregroundAvailable)
        assertEquals(false, bookOnly.available)
        canonical.writeText("tampered")
        assertEquals(AskAvailabilityState.UNREADABLE, authority.fresh(bookId).state)
    }

    @Test fun missingBookIsUnavailableAndGeneratedFixtureCanAsk() = runBlocking {
        val dao = db.storyGlassDao()
        val authority = AskAvailabilityAuthority(context, dao)
        assertEquals(AskAvailabilityState.UNAVAILABLE, authority.fresh(null).state)
        dao.insertBook(BookEntity("generated", "Generated", 10, 0, 1, "generated"))
        assertEquals(AskAvailabilityState.AVAILABLE, authority.fresh("generated").state)
    }
}
