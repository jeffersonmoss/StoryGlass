package com.storyglass.narration.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryContractTest {

    private fun book(
        bookId: String,
        title: String = "Title",
        author: String? = "Author",
        offset: Int = 0,
        length: Int = 1000,
        updatedAtEpochMs: Long = 0L,
        editionId: String? = null,
        ready: Boolean = false
    ) = LibraryBook(
        bookId = bookId,
        title = title,
        author = author,
        canonicalOffset = offset,
        canonicalLength = length,
        updatedAtEpochMs = updatedAtEpochMs,
        editionId = editionId,
        bibleReady = ready,
        bibleLabel = if (ready) LibraryContract.BIBLE_READY else LibraryContract.BIBLE_MISSING
    )

    @Test fun automationMarkersAreExact() {
        assertEquals("Import book", LibraryContract.IMPORT_BOOK)
        assertEquals("Library", LibraryContract.SHELF_TITLE)
        assertEquals("Export canonical:abc123", LibraryContract.exportDescription("abc123"))
        assertEquals("Attach Story Bible:abc123", LibraryContract.attachDescription("abc123"))
        assertEquals("library-title:abc123", LibraryContract.titleTestTag("abc123"))
        assertEquals("library-progress:abc123", LibraryContract.progressTestTag("abc123"))
        assertEquals("Book options:abc123", LibraryContract.optionsDescription("abc123"))
        assertEquals(48, LibraryContract.MIN_TOUCH_TARGET_DP)
    }

    @Test fun bothStoryBibleLabelsAreExactAndDistinct() {
        assertEquals("Story Bible attached", LibraryContract.BIBLE_READY)
        assertEquals("No Story Bible", LibraryContract.BIBLE_MISSING)
        assertFalse(LibraryContract.BIBLE_READY == LibraryContract.BIBLE_MISSING)
        // Neither label is a substring of the other, so an exact-text matcher cannot confuse them.
        assertFalse(LibraryContract.BIBLE_READY.contains(LibraryContract.BIBLE_MISSING))
        assertFalse(LibraryContract.BIBLE_MISSING.contains(LibraryContract.BIBLE_READY))
    }

    @Test fun everyBookCarriesExactlyOneStoryBibleLabel() {
        val imported = book("imported:e1", editionId = "e1", ready = true)
        val unattached = book("imported:e2", editionId = "e2", ready = false)
        val generated = book("synthetic-observatory-v1")
        assertEquals(LibraryContract.BIBLE_READY, imported.bibleLabel)
        assertEquals(LibraryContract.BIBLE_MISSING, unattached.bibleLabel)
        assertEquals(LibraryContract.BIBLE_MISSING, generated.bibleLabel)
        assertTrue(imported.imported)
        assertTrue(unattached.imported)
        assertFalse(generated.imported)
    }

    @Test fun progressMathIsClampedAndTruthful() {
        assertEquals(0, LibraryContract.progressPercent(0, 1000))
        assertEquals(34, LibraryContract.progressPercent(340, 1000))
        assertEquals(100, LibraryContract.progressPercent(1000, 1000))
        assertEquals(100, LibraryContract.progressPercent(4000, 1000))
        assertEquals(0, LibraryContract.progressPercent(10, 0))
        assertEquals(0f, LibraryContract.progressFraction(0, 1000), 0f)
        assertEquals(1f, LibraryContract.progressFraction(9999, 1000), 0f)
        assertEquals(0f, LibraryContract.progressFraction(5, 0), 0f)
        // Very long books must not overflow the percentage multiply.
        assertEquals(50, LibraryContract.progressPercent(1_000_000_000, 2_000_000_000))
        assertEquals(99, LibraryContract.progressPercent(2_000_000_000, 2_020_000_000))
    }

    @Test fun shelfSubtitleAndSpineGlyphStayReadable() {
        assertEquals("1 book", LibraryContract.shelfSubtitle(1))
        assertEquals("0 books", LibraryContract.shelfSubtitle(0))
        assertEquals("4 books", LibraryContract.shelfSubtitle(4))
        assertEquals("C", LibraryContract.spineInitial("Cloud Station"))
        assertEquals("S", LibraryContract.spineInitial("  synthetic observatory"))
        assertEquals("7", LibraryContract.spineInitial("7 Days"))
        assertEquals("•", LibraryContract.spineInitial("—"))
        assertEquals("•", LibraryContract.spineInitial(""))
    }

    @Test fun cardTestTagsAreDeterministicAndUnique() {
        assertEquals("library-card:imported:e1", LibraryContract.cardTestTag("imported:e1"))
        assertFalse(LibraryContract.cardTestTag("a") == LibraryContract.cardTestTag("b"))
    }

    @Test fun shelfKeepsEveryBookAndSortsByMostRecentTouch() {
        val books = listOf(
            book("a", title = "Alpha", offset = 10, updatedAtEpochMs = 100L),
            book("b", title = "Beta", offset = 0, updatedAtEpochMs = 900L),
            book("c", title = "Gamma", offset = 5, updatedAtEpochMs = 500L),
            book("d", title = "Delta", offset = 0, updatedAtEpochMs = 50L)
        )
        val shelf = LibraryShelf.arrange(books)
        assertNull(shelf.continueReading)
        assertEquals(listOf("b", "c", "a", "d"), shelf.shelf.map { it.bookId })
        assertEquals(books.size, shelf.shelf.size)
    }

    @Test fun freshImportedBooksWithoutReadTimeDoNotOutrankRecentlyReadBooks() {
        val recentlyRead = book(
            "read", offset = 400, updatedAtEpochMs = 900L, editionId = "read-edition"
        )
        val freshImport = book(
            "fresh", offset = 0, updatedAtEpochMs = 0L, editionId = "fresh-edition"
        )

        assertEquals(
            listOf("read", "fresh"),
            LibraryShelf.arrange(listOf(freshImport, recentlyRead)).shelf.map { it.bookId }
        )
    }

    @Test fun shelfIncludesBooksAtZeroAndOneHundredPercent() {
        val shelf = LibraryShelf.arrange(listOf(
            book("complete", offset = 1000, updatedAtEpochMs = 2L),
            book("unread", offset = 0, updatedAtEpochMs = 1L)
        ))
        assertNull(shelf.continueReading)
        assertEquals(listOf("complete", "unread"), shelf.shelf.map { it.bookId })
        assertEquals(100, shelf.shelf.first().progressPercent)
        assertEquals(0, shelf.shelf.last().progressPercent)
        assertFalse(shelf.isEmpty)
    }

    @Test fun recencyTieBreaksDeterministicallyOnBookId() {
        val shelf = LibraryShelf.arrange(listOf(
            book("z", offset = 1, updatedAtEpochMs = 7L),
            book("a", offset = 1, updatedAtEpochMs = 7L)
        ))
        assertEquals(listOf("a", "z"), shelf.shelf.map { it.bookId })
    }

    @Test fun emptyLibraryIsReportedAsEmpty() {
        val shelf = LibraryShelf.arrange(emptyList())
        assertNull(shelf.continueReading)
        assertTrue(shelf.shelf.isEmpty())
        assertTrue(shelf.isEmpty)
    }

    @Test fun cardDescriptionRepeatsTheVisibleBibleState() {
        val ready = book("imported:e1", title = "Cloud Station", author = "Alex Example", offset = 340, length = 1000,
            editionId = "e1", ready = true)
        assertEquals(
            "Cloud Station. By Alex Example. Story Bible attached.",
            ready.cardDescription
        )
        val missing = book("synthetic-observatory-v1", title = "Synthetic Observatory", author = null)
        assertEquals(
            "Synthetic Observatory. By Unknown author. No Story Bible.",
            missing.cardDescription
        )
    }
}
