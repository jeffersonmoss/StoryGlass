package com.storyglass.narration.importer

import java.io.File

/** A private, incomplete source copy. It is never a readable library item. */
class StagedBook internal constructor(
    internal val file: File,
    internal val sourceName: String = file.name
)

/** Compatibility name retained for the existing EPUB parser and its tests. */
typealias StagedEpub = StagedBook

data class EditionIdentity(
    val editionId: String,
    val sourceSha256: String,
    val canonicalSha256: String,
    val extractionProfile: String,
    val canonicalLength: Int,
    val paragraphCount: Int
)

data class EditionChapter(val canonicalStart: Int, val label: String) {
    init {
        require(canonicalStart >= 0)
        require(label.isNotBlank() && label.length <= 200)
    }
}

// Upper bound preserves the last label when several printed pages have one offset.
private inline fun <T> List<T>.atOrBefore(offset: Int, start: (T) -> Int): T? {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (start(this[mid]) <= offset) low = mid + 1 else high = mid
    }
    return getOrNull(low - 1)
}

class ChapterIndex(chapters: List<EditionChapter>) {
    val chapters: List<EditionChapter> = chapters.sortedBy(EditionChapter::canonicalStart).also {
        require(it.size <= MAX_CHAPTERS)
        require(it.zipWithNext().all { (first, second) -> first.canonicalStart < second.canonicalStart })
    }

    fun at(canonicalOffset: Int): EditionChapter? = chapters.atOrBefore(canonicalOffset) { it.canonicalStart }

    fun labelAt(canonicalOffset: Int, bookTitle: String): String =
        at(canonicalOffset)?.label ?: if (chapters.isEmpty()) bookTitle else "Front matter"

    companion object { const val MAX_CHAPTERS = 2_000 }
}

data class EditionPage(val canonicalStart: Int, val label: String) {
    init {
        require(canonicalStart >= 0)
        require(label.isNotBlank() && label.length <= 40)
    }
}

class PageIndex(pages: List<EditionPage>, val estimated: Boolean) {
    val pages: List<EditionPage> = pages.sortedBy(EditionPage::canonicalStart).also {
        require(it.isNotEmpty())
        require(it.size <= MAX_PAGES)
        require(it.map { page -> page.label.lowercase(java.util.Locale.ROOT) }.distinct().size == it.size)
    }

    fun at(canonicalOffset: Int): EditionPage? = pages.atOrBefore(canonicalOffset) { it.canonicalStart }

    fun offsetFor(label: String): Int? {
        val normalized = label.trim()
        return pages.firstOrNull { it.label.equals(normalized, ignoreCase = true) }?.canonicalStart
    }

    companion object { const val MAX_PAGES = 20_000 }
}

object EstimatedPageIndex {
    const val WORDS_PER_PAGE = 344

    fun from(canonicalText: String): PageIndex {
        val pages = mutableListOf(EditionPage(0, "1"))
        var offset = 0
        var wordIndex = 0
        while (offset < canonicalText.length) {
            val codePoint = canonicalText.codePointAt(offset)
            if (!Character.isLetterOrDigit(codePoint)) {
                offset += Character.charCount(codePoint)
                continue
            }
            if (wordIndex > 0 && wordIndex % WORDS_PER_PAGE == 0) {
                pages += EditionPage(offset, (wordIndex / WORDS_PER_PAGE + 1).toString())
            }
            wordIndex++
            offset += Character.charCount(codePoint)
            while (offset < canonicalText.length) {
                val continuation = canonicalText.codePointAt(offset)
                if (!isWordContinuation(continuation)) break
                offset += Character.charCount(continuation)
            }
        }
        return PageIndex(pages, estimated = true)
    }

    private fun isWordContinuation(codePoint: Int): Boolean {
        if (Character.isLetterOrDigit(codePoint) || codePoint == '’'.code || codePoint == '\''.code ||
            codePoint == '_'.code || codePoint == '-'.code
        ) {
            return true
        }
        return when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> false
        }
    }
}

/** An optional display-only range on the edition's existing canonical UTF-16 clock. */
data class CanonicalItalicSpan(val start: Int, val endExclusive: Int)

class ParsedEdition internal constructor(
    val identity: EditionIdentity,
    val title: String,
    val author: String?,
    val canonicalText: String,
    val chapterIndex: ChapterIndex,
    val pageIndex: PageIndex,
    internal val staged: StagedBook,
    val readingStartOffset: Int? = null,
    val italicSpans: List<CanonicalItalicSpan> = emptyList()
)

sealed class ImportFailure(message: String) : Exception(message) {
    class Unsupported(message: String = "This is not a supported DRM-free book format.") : ImportFailure(message)
    class DrmProtected : ImportFailure("This book is DRM-protected and cannot be opened by StoryGlass.")
    class Malformed(
        val stage: MalformedStage = MalformedStage.UNKNOWN
    ) : ImportFailure("This book could not be validated safely.")
    class TooLarge : ImportFailure("This book exceeds the bounded import limits.")
}

enum class MalformedStage {
    UNKNOWN,
    ARCHIVE_PATH,
    ARCHIVE_ENTRY,
    ARCHIVE_CONTENT,
    CONTAINER,
    PACKAGE,
    SPINE_REFERENCE,
    XHTML,
    FORMAT,
    TEXT,
    OFFICE,
    RTF,
    NATIVE_DECODER
}

internal inline fun <T> malformedAt(stage: MalformedStage, block: () -> T): T = try {
    block()
} catch (failure: ImportFailure.Malformed) {
    if (failure.stage != MalformedStage.UNKNOWN) throw failure
    throw ImportFailure.Malformed(stage)
}

object ImportProfiles {
    const val EPUB_TEXT_V1 = "storyglass-epub-text-nfc-utf16-v1"
    const val TXT_TEXT_V1 = "storyglass-txt-text-nfc-utf16-v1"
    const val MARKDOWN_TEXT_V1 = "storyglass-markdown-text-nfc-utf16-v1"
    const val HTML_TEXT_V1 = "storyglass-html-text-nfc-utf16-v1"
    const val FB2_TEXT_V1 = "storyglass-fb2-text-nfc-utf16-v1"
    const val RTF_TEXT_V1 = "storyglass-rtf-text-nfc-utf16-v1"
    const val DOCX_TEXT_V1 = "storyglass-docx-text-nfc-utf16-v1"
    const val ODT_TEXT_V1 = "storyglass-odt-text-nfc-utf16-v1"
    const val MOBI_TEXT_V1 = "storyglass-mobi-text-nfc-utf16-v1"
    const val LIT_TEXT_V1 = "storyglass-lit-text-nfc-utf16-v1"
}

enum class ProductionInstallMode { BOOK_ONLY, BOOK_WITH_BUNDLE_REQUIRED }
enum class GeneratedInstallFault { NONE, AFTER_FILES_BEFORE_DATABASE, AFTER_BUNDLE_FILE_BEFORE_DATABASE }

abstract class ProductionImportAuthorization internal constructor(
    internal val generatedFault: GeneratedInstallFault
)
