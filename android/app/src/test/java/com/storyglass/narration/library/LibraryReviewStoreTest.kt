package com.storyglass.narration.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.library.reviews.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryReviewStoreTest {
    private lateinit var root: File
    private lateinit var database: LibraryReviewDatabase
    private lateinit var store: LibraryReviewStore
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val first = ReviewOrigin("book-a", "First book", "Flynn, Michael", "edition-a")
    private val second = ReviewOrigin("book-b", "Second book", "Michael Flynn", "edition-b")
    private fun open() {
        database = Room.databaseBuilder(context, LibraryReviewDatabase::class.java, File(root, "notes.db").absolutePath).build()
        store = LibraryReviewStore(database) { 100L }
    }
    @Before fun setup() {
        root = Files.createTempDirectory("StoryGlass review store tests.").toFile()
        File(root, "TEMP_README.md").writeText("owner: LibraryReviewStoreTest\nshared: no\npurpose: generated note/revision durability tests\ncreating chat/machine: StoryGlass JVM tests on local machine\ndate: ${java.time.LocalDate.now()}\nretention: test finally\nexpensive: no\n")
        open()
    }
    @After fun cleanup() { database.close(); root.deleteRecursively() }

    @Test fun notesReopenDurablyAndAuthorNotesAreSharedWithPerRevisionBookProvenance() = runBlocking {
        store.save(first, store.load(first), "Book opinion", "Author opinion")
        database.close(); open()
        val other = store.load(second)
        assertEquals("", other.bookText)
        assertEquals("Author opinion", other.authorText)
        store.save(second, other, "Another book opinion", "More author notes")
        val revisions = database.reviews().revisions()
        assertEquals(4, revisions.size)
        assertEquals(listOf("book-a", "book-b"), revisions.filter { it.scope == "AUTHOR" }.map { it.originBookId })
        assertEquals(listOf("First book", "Second book"), revisions.filter { it.scope == "AUTHOR" }.map { it.originTitle })
        assertEquals("Book opinion", store.load(first).bookText)
    }

    @Test fun overlappingAuthorFirstSavesConflictWithoutPartiallySavingOtherTab() = runBlocking {
        val a = store.load(first); val b = store.load(second)
        assertTrue(store.save(first, a, "", "First author note") is ReviewSaveResult.Saved)
        assertSame(ReviewSaveResult.Conflict, store.save(second, b, "Must not leak", "Stale author note"))
        assertEquals("", store.load(second).bookText)
        assertEquals("First author note", store.load(second).authorText)
        assertEquals(1, database.reviews().revisions().size)
    }

    @Test fun existingAuthorEditConflictPreservesLatestRevision() = runBlocking {
        store.save(first, store.load(first), "", "Original")
        val stale = store.load(first)
        store.save(second, store.load(second), "", "Updated elsewhere")
        assertSame(ReviewSaveResult.Conflict, store.save(first, stale, "Book draft", "Stale overwrite"))
        assertEquals("Updated elsewhere", store.load(first).authorText)
        assertEquals("", store.load(first).bookText)
    }

    @Test fun emptyUnchangedCreatesNothingAndExplicitClearingRecordsWithdrawal() = runBlocking {
        store.save(first, store.load(first), "", "")
        assertTrue(database.reviews().revisions().isEmpty())
        store.save(first, store.load(first), "Liked it", "")
        store.save(first, store.load(first), "Liked it", "")
        assertEquals(1, database.reviews().revisions().size)
        store.save(first, store.load(first), "", "")
        assertEquals("", database.reviews().revisions().last().text)
        assertEquals("book-a", database.reviews().revisions().last().originBookId)
        assertEquals(2, database.reviews().revisions().size)
    }

    @Test fun lengthyNotesAreNotArbitrarilyTruncatedOrRejectedAndUnknownAuthorIsIsolated() = runBlocking {
        val text = "Natural-language opinion. ".repeat(1_500)
        store.save(first, store.load(first), text, "")
        assertEquals(text, store.load(first).bookText)
        assertNull(store.load(first.copy(author = null)).authorKey)
    }
}
