package com.storyglass.narration.library

import androidx.compose.runtime.saveable.listSaver

data class LibraryViewState(
    val sort: LibrarySort = LibrarySort.RECENCY,
    val authorOrder: LibraryAuthorOrder = LibraryAuthorOrder.LAST_NAME,
    val selectedBookId: String? = null,
    val expandedAuthors: Set<String> = emptySet()
) {
    fun chooseSort(next: LibrarySort): LibraryViewState = when {
        next == LibrarySort.AUTHOR && sort == LibrarySort.AUTHOR -> copy(authorOrder =
            if (authorOrder == LibraryAuthorOrder.LAST_NAME) LibraryAuthorOrder.FIRST_NAME else LibraryAuthorOrder.LAST_NAME)
        next == LibrarySort.AUTHOR -> copy(sort = next, authorOrder = LibraryAuthorOrder.LAST_NAME, expandedAuthors = emptySet())
        else -> copy(sort = next)
    }

    fun toggleAuthor(key: String) = copy(expandedAuthors =
        if (key in expandedAuthors) expandedAuthors - key else expandedAuthors + key)

    fun reconcile(bookIds: Set<String>, loaded: Boolean) =
        if (loaded && selectedBookId != null && selectedBookId !in bookIds) copy(selectedBookId = null) else this

    companion object {
        val Saver = listSaver<LibraryViewState, String>(
            save = { listOf(it.sort.name, it.authorOrder.name, it.selectedBookId.orEmpty()) + it.expandedAuthors.sorted() },
            restore = { values -> LibraryViewState(
                LibrarySort.fromStored(values[0]), LibraryAuthorOrder.valueOf(values[1]),
                values[2].takeIf { it.isNotEmpty() }, values.drop(3).toSet()
            ) }
        )
    }
}
