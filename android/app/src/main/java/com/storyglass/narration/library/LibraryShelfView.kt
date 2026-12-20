package com.storyglass.narration.library

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.storyglass.narration.reader.ReaderBookScrollbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Library behavior shared by production and Compose acceptance tests. Visuals live in the shelf components. */
@Composable
fun LibraryShelfView(
    books: List<LibraryBook>, status: String?, initialSort: LibrarySort,
    onSortSaved: (LibrarySort) -> Unit,
    onOpen: (String) -> Unit, onReview: (LibraryBook) -> Unit,
    importBook: (() -> Unit)? = null,
    exportCanonical: ((String) -> Unit)? = null,
    attachBundle: ((String) -> Unit)? = null,
    attachAudiobook: ((String) -> Unit)? = null,
    booksLoaded: Boolean = true
) {
    var view by rememberSaveable(stateSaver = LibraryViewState.Saver) { mutableStateOf(LibraryViewState(sort = initialSort)) }
    val projection = remember(books, view.sort, view.authorOrder, view.expandedAuthors) {
        LibraryProjection.build(books, view.sort, view.authorOrder, view.expandedAuthors)
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var navigation by remember { mutableStateOf<Job?>(null) }
    var pendingAnchor by remember { mutableStateOf<String?>(null) }
    var navigationVersion by remember { mutableLongStateOf(0L) }
    val rowKeys = projection.rows.map { it.key }
    val membership = books.map { it.bookId }.toSet()
    val prefixCount = if (status == null) 0 else 1

    fun cancelNavigation() {
        navigation?.cancel(); navigation = null; pendingAnchor = null; navigationVersion++
    }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) cancelNavigation() }
    }
    LaunchedEffect(membership, booksLoaded) {
        view = view.reconcile(membership, booksLoaded)
    }
    LaunchedEffect(navigationVersion, rowKeys, prefixCount) {
        val key = pendingAnchor ?: return@LaunchedEffect
        val version = navigationVersion
        navigation?.cancel()
        navigation = scope.launch {
            repeat(2) {
                val index = rowKeys.indexOf(key)
                if (index < 0) return@launch
                list.scrollToItem(index + prefixCount)
                yield()
                if (list.layoutInfo.visibleItemsInfo.any { it.key == key }) {
                    if (version == navigationVersion) pendingAnchor = null
                    return@launch
                }
            }
            if (version == navigationVersion) pendingAnchor = null
        }
    }

    fun scrub(index: Int) {
        cancelNavigation()
        navigation = scope.launch { list.scrollToItem(index.coerceIn(0, (list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))) }
    }

    Column(Modifier.fillMaxSize()) {
        LibraryShelfHeader(books.size, view.sort, onSortChange = { next ->
            cancelNavigation()
            val nextView = view.chooseSort(next)
            view = nextView
            onSortSaved(nextView.sort)
            pendingAnchor = LibraryProjection.build(books, nextView.sort, nextView.authorOrder, nextView.expandedAuthors)
                .anchorKey(nextView.selectedBookId)
            navigationVersion++
        }, authorOrder = view.authorOrder)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().testTag(LibraryContract.SHELF_TEST_TAG), state = list,
                contentPadding = PaddingValues(top = 2.dp, bottom = 10.dp)) {
                status?.let { message -> item(key = "library-notice") { LibraryNotice(message, emphasis = true) } }
                if (books.isEmpty()) item(key = "library-empty") { LibraryNotice(LibraryContract.EMPTY_SHELF) }
                items(projection.rows, key = { it.key }) { row ->
                    when (row) {
                        is LibraryRow.Author -> LibraryAuthorHeading(row.group, row.expanded,
                            containsSelection = row.group.books.any { it.bookId == view.selectedBookId },
                            onToggle = { cancelNavigation(); view = view.toggleAuthor(row.group.key) })
                        is LibraryRow.Book -> {
                            val book = row.book
                            Box(Modifier.padding(start = if (row.authorKey == null) 0.dp else 12.dp)) {
                                LibraryBookCard(book, promoted = false,
                                    onOpen = { view = view.copy(selectedBookId = book.bookId); onOpen(book.bookId) },
                                    onExportCanonical = exportCanonical?.let { { it(book.bookId) } },
                                    onAttachBundle = attachBundle?.let { { it(book.bookId) } },
                                    onAttachAudiobook = attachAudiobook?.let { { it(book.bookId) } },
                                    selected = view.selectedBookId == book.bookId,
                                    onSelect = { view = view.copy(selectedBookId = book.bookId) },
                                    onReview = { view = view.copy(selectedBookId = book.bookId); onReview(book) })
                            }
                        }
                    }
                }
            }
            ReaderBookScrollbar(
                canonicalLength = (list.layoutInfo.totalItemsCount - 1).coerceAtLeast(1),
                visibleOffset = list.firstVisibleItemIndex,
                scrollPosition = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset,
                visibleSpan = list.layoutInfo.visibleItemsInfo.size,
                enabled = list.canScrollForward || list.canScrollBackward,
                onScrubStart = { cancelNavigation() }, onScrub = ::scrub, onScrubFinished = ::scrub,
                modifier = Modifier.align(Alignment.CenterEnd).testTag("library-scrollbar")
            )
        }
        importBook?.let { LibraryImportBar(it) }
    }
}
