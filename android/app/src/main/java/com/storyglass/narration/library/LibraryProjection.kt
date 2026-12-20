package com.storyglass.narration.library

import com.storyglass.narration.core.AuthorNames

enum class LibraryAuthorOrder { LAST_NAME, FIRST_NAME }

data class LibraryAuthorGroup(
    val key: String,
    val displayName: String,
    val books: List<LibraryBook>,
    val firstNameKey: String,
    val lastNameKey: String,
    val missing: Boolean
)

sealed interface LibraryRow {
    val key: String
    data class Book(val book: LibraryBook, val authorKey: String? = null) : LibraryRow {
        override val key = "book:${book.bookId}"
    }
    data class Author(val group: LibraryAuthorGroup, val expanded: Boolean) : LibraryRow {
        override val key = "group:${group.key}"
    }
}

data class LibraryProjection(val rows: List<LibraryRow>, val authors: List<LibraryAuthorGroup>) {
    /** A collapsed selected book anchors to its author heading; selection never expands a group. */
    fun anchorKey(bookId: String?): String? {
        if (bookId == null) return null
        rows.filterIsInstance<LibraryRow.Book>().firstOrNull { it.book.bookId == bookId }?.let { return it.key }
        return authors.firstOrNull { group -> group.books.any { it.bookId == bookId } }?.let { "group:${it.key}" }
    }

    companion object {
        fun build(
            books: List<LibraryBook>, sort: LibrarySort, order: LibraryAuthorOrder,
            expanded: Set<String>
        ): LibraryProjection {
            if (sort != LibrarySort.AUTHOR) return LibraryProjection(
                LibraryShelf.arrange(books, sort).shelf.map { LibraryRow.Book(it) }, emptyList()
            )
            val groups = books.groupBy { AuthorNames.parse(it.author).groupKey }.map { (key, members) ->
                // Explicit comma evidence wins independently of input order, recency or title order.
                val name = members.map { AuthorNames.parse(it.author) }.sortedWith(
                    compareBy<com.storyglass.narration.core.AuthorName> { !it.explicitSurname }
                        .thenBy { it.lastNameKey }.thenBy { it.firstNameKey }.thenBy { it.displayName }
                ).first()
                LibraryAuthorGroup(key, name.displayName, LibraryShelf.arrange(members, LibrarySort.TITLE).shelf,
                    name.firstNameKey, name.lastNameKey, name.missing)
            }.sortedWith(compareBy<LibraryAuthorGroup> { it.missing }
                .thenBy { if (order == LibraryAuthorOrder.LAST_NAME) it.lastNameKey else it.firstNameKey }
                .thenBy { if (order == LibraryAuthorOrder.LAST_NAME) it.firstNameKey else it.lastNameKey }
                .thenBy { it.key })
            return LibraryProjection(buildList {
                groups.forEach { group ->
                    add(LibraryRow.Author(group, group.key in expanded))
                    if (group.key in expanded) group.books.forEach { add(LibraryRow.Book(it, group.key)) }
                }
            }, groups)
        }
    }
}
