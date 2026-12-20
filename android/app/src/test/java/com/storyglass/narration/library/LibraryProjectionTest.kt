package com.storyglass.narration.library

import com.storyglass.narration.core.AuthorNames
import org.junit.Assert.*
import org.junit.Test

class LibraryProjectionTest {
    private fun book(id: String, title: String, author: String?, recency: Long = 0) =
        LibraryBook(id, title, author, 0, 1_000, recency, id, false, LibraryContract.BIBLE_MISSING)
    private val books = listOf(book("one", "Zebra", "Le Guin, Ursula K.", 50),
        book("two", "alpha", "Ursula K. Le Guin", 100), book("three", "Beta", "Mary Gentle", 20),
        book("four", "Gamma", null, 10))

    @Test fun commaCreditsDisplayNaturallyAndSuffixesOrganizationsRemainIntact() {
        assertEquals("Michael Flynn", AuthorNames.parse("Flynn, Michael").displayName)
        assertEquals("C.J. Cherryh", AuthorNames.parse("Cherryh, C.J.").displayName)
        assertEquals("le guin", AuthorNames.parse("Ursula K. Le Guin").lastNameKey)
        assertEquals("Martin Luther King Jr.", AuthorNames.parse("Martin Luther King, Jr.").displayName)
        assertEquals("Smith & Co., Ltd.", AuthorNames.parse("Smith & Co., Ltd.").displayName)
        assertEquals("Smith, Jane; Doe, John", AuthorNames.parse("Smith, Jane; Doe, John").displayName)
        assertEquals("Ada Lovelace, Grace Hopper", AuthorNames.parse("Ada Lovelace, Grace Hopper").displayName)
        assertTrue(AuthorNames.parse("  ").missing)
        assertEquals(AuthorNames.parse("Octavia E. Butler").groupKey, AuthorNames.parse("Butler, Octavia").groupKey)
        assertEquals(AuthorNames.parse("Iain M. Banks").groupKey, AuthorNames.parse("Iain Banks").groupKey)
    }

    @Test fun invertedAndNaturalNamesShareStableGroupAndExplicitKeysRegardlessOfInputOrder() {
        val a = LibraryProjection.build(books, LibrarySort.AUTHOR, LibraryAuthorOrder.LAST_NAME, emptySet())
        val b = LibraryProjection.build(books.reversed(), LibrarySort.AUTHOR, LibraryAuthorOrder.LAST_NAME, emptySet())
        assertEquals(a, b)
        val group = a.authors.single { it.books.size == 2 }
        assertEquals("Ursula K. Le Guin", group.displayName)
        assertEquals("le guin", group.lastNameKey)
        assertEquals(listOf("two", "one"), group.books.map { it.bookId })
        assertEquals(3, a.rows.size)
        assertTrue(a.rows.all { it is LibraryRow.Author })
        assertTrue(a.authors.last().missing)
    }

    @Test fun titleAndNewRetainEveryBookWithStableDeterministicOrder() {
        assertEquals(listOf("two", "three", "four", "one"),
            LibraryProjection.build(books, LibrarySort.TITLE, LibraryAuthorOrder.LAST_NAME, emptySet()).rows
                .map { (it as LibraryRow.Book).book.bookId })
        assertEquals(listOf("two", "one", "three", "four"),
            LibraryProjection.build(books, LibrarySort.RECENCY, LibraryAuthorOrder.LAST_NAME, emptySet()).rows
                .map { (it as LibraryRow.Book).book.bookId })
    }

    @Test fun selectionAnchorsToCollapsedHeadingWithoutExpandingAndToBookWhenExpanded() {
        val collapsed = LibraryProjection.build(books, LibrarySort.AUTHOR, LibraryAuthorOrder.LAST_NAME, emptySet())
        val key = AuthorNames.parse(books.first().author).groupKey
        assertEquals("group:$key", collapsed.anchorKey("one"))
        assertTrue(collapsed.rows.none { it is LibraryRow.Book })
        val expanded = LibraryProjection.build(books, LibrarySort.AUTHOR, LibraryAuthorOrder.LAST_NAME, setOf(key))
        assertEquals("book:one", expanded.anchorKey("one"))
        assertNull(expanded.anchorKey("gone"))
    }

    @Test fun authorEntryCollapsesAllAndRetapChangesOrderWithoutLosingSelectionOrExpansions() {
        val initial = LibraryViewState(selectedBookId = "one", expandedAuthors = setOf("old"))
        val entered = initial.chooseSort(LibrarySort.AUTHOR)
        assertTrue(entered.expandedAuthors.isEmpty())
        assertEquals(LibraryAuthorOrder.LAST_NAME, entered.authorOrder)
        val opened = entered.toggleAuthor("one-group").toggleAuthor("another-group")
        val toggled = opened.chooseSort(LibrarySort.AUTHOR)
        assertEquals(LibraryAuthorOrder.FIRST_NAME, toggled.authorOrder)
        assertEquals(opened.expandedAuthors, toggled.expandedAuthors)
        assertEquals("one", toggled.selectedBookId)
        val reentered = toggled.chooseSort(LibrarySort.TITLE).chooseSort(LibrarySort.AUTHOR)
        assertTrue(reentered.expandedAuthors.isEmpty())
        assertEquals(LibraryAuthorOrder.LAST_NAME, reentered.authorOrder)
    }

    @Test fun membershipReconciliationDistinguishesLoadingFromCollapsedAndFinalRemoval() {
        val selected = LibraryViewState(sort = LibrarySort.AUTHOR, selectedBookId = "one")
        assertEquals("one", selected.reconcile(emptySet(), loaded = false).selectedBookId)
        assertNull(selected.reconcile(setOf("two"), loaded = true).selectedBookId)
        assertNull(selected.reconcile(emptySet(), loaded = true).selectedBookId)
        val before = LibraryProjection.build(books, LibrarySort.AUTHOR, LibraryAuthorOrder.LAST_NAME, emptySet())
        val after = LibraryProjection.build(books.filterNot { it.bookId == "one" }, LibrarySort.AUTHOR,
            LibraryAuthorOrder.LAST_NAME, emptySet())
        assertEquals(before.rows.map { it.key }, after.rows.map { it.key }) // Heading keys alone cannot detect this removal.
    }
}
