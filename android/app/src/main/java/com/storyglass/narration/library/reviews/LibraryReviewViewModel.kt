package com.storyglass.narration.library.reviews

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.storyglass.narration.library.LibraryBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class ReviewEditorSession(
    val origin: ReviewOrigin,
    val loaded: LibraryReviewSnapshot? = null,
    val bookText: String = "",
    val authorText: String = "",
    val readFailed: Boolean = false,
    val saving: Boolean = false,
    val status: String? = null,
    val conflict: Boolean = false
)

/** Retains drafts AND their original revision IDs across Activity recreation, without Bundle size limits. */
class LibraryReviewViewModel(
    private val store: LibraryReviewAccess,
    private val workerScope: CoroutineScope? = null
) : ViewModel() {
    var session by mutableStateOf<ReviewEditorSession?>(null)
        private set
    private var operation = 0L
    private var job: Job? = null
    private val scope get() = workerScope ?: viewModelScope

    fun open(book: LibraryBook): Job? {
        if (session != null) return job
        session = ReviewEditorSession(ReviewOrigin(book.bookId, book.title, book.author, book.editionId))
        return reload()
    }

    fun reload(): Job? {
        val current = session?.takeUnless { it.saving } ?: return null
        job?.cancel()
        val token = ++operation
        session = current.copy(loaded = null, readFailed = false, status = null, conflict = false)
        return scope.launch {
            try {
                val loaded = store.load(current.origin)
                if (token == operation) session = current.copy(loaded = loaded,
                    bookText = loaded.bookText, authorText = loaded.authorText,
                    readFailed = false, status = null, conflict = false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == operation) session = if (current.loaded != null) current.copy(
                    readFailed = false, conflict = false,
                    status = "Could not reload notes. Your drafts are still here; try again."
                ) else current.copy(readFailed = true, conflict = false)
            }
        }.also { job = it }
    }

    fun editBook(text: String) { editable()?.let { session = it.copy(bookText = text) } }
    fun editAuthor(text: String) { editable()?.takeIf { it.loaded?.authorKey != null }?.let { session = it.copy(authorText = text) } }
    private fun editable() = session?.takeIf { it.loaded != null && !it.readFailed && !it.saving }
    fun keepDrafts() { session?.let { session = it.copy(conflict = false) } }
    fun close() {
        if (session?.saving == true) return
        operation++; job?.cancel(); session = null
    }

    fun save(): Job? {
        val draft = editable() ?: return null
        val loaded = requireNotNull(draft.loaded)
        val token = ++operation
        session = draft.copy(saving = true)
        return scope.launch {
            try {
                val result = store.save(draft.origin, loaded, draft.bookText, draft.authorText)
                if (token == operation) session = when (result) {
                    is ReviewSaveResult.Saved -> null
                    ReviewSaveResult.Conflict -> draft.copy(
                        status = "These notes changed elsewhere. Your drafts are still here.", conflict = true)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == operation) session = draft.copy(status = "Could not save notes. Your drafts are still here; try again.")
            }
        }.also { job = it }
    }

    override fun onCleared() { operation++; job?.cancel(); super.onCleared() }
}
