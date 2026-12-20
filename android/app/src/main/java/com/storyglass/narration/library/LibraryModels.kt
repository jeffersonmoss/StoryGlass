package com.storyglass.narration.library

import java.util.Locale
import com.storyglass.narration.core.AuthorNames

/**
 * Presentation contract for the library bookshelf.
 *
 * Everything here is automation-visible. The exact strings and content descriptions are device
 * contracts used by acceptance tooling; treat them as frozen unless the contract itself changes.
 * The two Story Bible labels are deliberately mirrored from `MainActivity`, which owns the
 * authenticated-edition state and therefore owns the authoritative mapping.
 */
object LibraryContract {
    const val SHELF_TITLE = "Library"
    const val IMPORT_BOOK = "Import book"
    const val BIBLE_READY = "Story Bible attached"
    const val BIBLE_MISSING = "No Story Bible"
    const val EXPORT_LABEL = "Export"
    const val ATTACH_LABEL = "Attach Bible"
    const val ATTACH_AUDIOBOOK_LABEL = "Attach audiobook"
    const val CONTINUE_EYEBROW = "CONTINUE READING"
    const val EMPTY_SHELF = "Import an EPUB or a complete .cb book to begin. Tap once to select a book and twice to open it."
    const val SETTINGS_ACTION = "Settings"
    const val INSTRUCTIONS_ACTION = "Instructions"
    const val WORDMARK = "StoryGlass"

    /** Every interactive Library control must reach this in both dimensions. */
    const val MIN_TOUCH_TARGET_DP = 48

    const val SHELF_TEST_TAG = "library-shelf"
    const val CONTINUE_TEST_TAG = "library-continue"
    const val IMPORT_TEST_TAG = "library-import"
    const val TOP_BAR_TEST_TAG = "library-top-bar"

    fun cardTestTag(bookId: String): String = "library-card:$bookId"

    fun titleTestTag(bookId: String): String = "library-title:$bookId"

    fun progressTestTag(bookId: String): String = "library-progress:$bookId"

    fun optionsDescription(bookId: String): String = "Book options:$bookId"

    fun exportDescription(editionId: String): String = "Export canonical:$editionId"

    fun attachDescription(editionId: String): String = "Attach Story Bible:$editionId"

    fun attachAudiobookDescription(editionId: String): String = "Attach audiobook:$editionId"

    fun shelfSubtitle(count: Int): String =
        if (count == 1) "1 book" else "$count books"

    fun progressPercent(canonicalOffset: Int, canonicalLength: Int): Int {
        if (canonicalLength <= 0) return 0
        val clamped = canonicalOffset.coerceIn(0, canonicalLength)
        return (clamped.toLong() * 100L / canonicalLength.toLong()).toInt()
    }

    fun progressFraction(canonicalOffset: Int, canonicalLength: Int): Float {
        if (canonicalLength <= 0) return 0f
        return (canonicalOffset.toFloat() / canonicalLength.toFloat()).coerceIn(0f, 1f)
    }

    /** Typographic spine glyph. Falls back to a neutral mark rather than an empty spine. */
    fun spineInitial(title: String): String =
        title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "•"
}

/**
 * A single shelf entry. `editionId` is non-null only for imported editions, which are the only
 * books that can carry a Story Bundle, be exported, or accept an attachment.
 */
data class LibraryBook(
    val bookId: String,
    val title: String,
    val author: String?,
    val canonicalOffset: Int,
    val canonicalLength: Int,
    val updatedAtEpochMs: Long,
    val editionId: String?,
    val bibleReady: Boolean,
    val bibleLabel: String
) {
    val imported: Boolean get() = editionId != null
    val started: Boolean get() = canonicalOffset > 0
    val progressPercent: Int get() = LibraryContract.progressPercent(canonicalOffset, canonicalLength)
    val progressFraction: Float get() = LibraryContract.progressFraction(canonicalOffset, canonicalLength)
    val spineInitial: String get() = LibraryContract.spineInitial(title)
    val authorLabel: String get() = AuthorNames.parse(author).displayName

    /** One spoken summary per card; visual progress is exposed separately as range semantics. */
    val cardDescription: String
        get() = "$title. By $authorLabel. $bibleLabel."
}

enum class LibrarySort(val label: String) {
    TITLE("Title"), AUTHOR("Author"), RECENCY("New");

    companion object {
        fun fromStored(value: String?): LibrarySort = entries.firstOrNull { it.name == value } ?: RECENCY
    }
}

/**
 * The library defaults to one recency-ordered list. Every book remains on the shelf, including books at
 * 100% progress and books that have not been started yet. `updatedAtEpochMs` is the later of
 * the real last-read time and the persisted edition-add time. Progress never determines order.
 */
data class LibraryShelf(val continueReading: LibraryBook?, val shelf: List<LibraryBook>) {
    val isEmpty: Boolean get() = continueReading == null && shelf.isEmpty()

    companion object {
        fun arrange(books: List<LibraryBook>, sort: LibrarySort = LibrarySort.RECENCY): LibraryShelf {
            fun key(value: String) = value.trim().lowercase(Locale.ROOT)
            val comparator = when (sort) {
                LibrarySort.RECENCY -> compareByDescending<LibraryBook> { it.updatedAtEpochMs }
                    .thenBy { it.bookId }
                LibrarySort.TITLE -> compareBy<LibraryBook> { key(it.title) }.thenBy { it.bookId }
                LibrarySort.AUTHOR -> compareBy<LibraryBook> { it.author.isNullOrBlank() }
                    .thenBy { key(it.author.orEmpty()) }.thenBy { key(it.title) }.thenBy { it.bookId }
            }
            return LibraryShelf(
                continueReading = null,
                shelf = books.sortedWith(comparator)
            )
        }
    }

    /** Count non-book prefix entries rather than assuming status/notice rows never change. */
    fun selectedItemIndex(bookId: String?, prefixItems: Int): Int? {
        if (bookId == null) return null
        val books = listOfNotNull(continueReading) + shelf
        return books.indexOfFirst { it.bookId == bookId }.takeIf { it >= 0 }?.plus(prefixItems)
    }
}
