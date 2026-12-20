package com.storyglass.narration.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.importer.EpubImportCoordinator
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.File
import java.util.UUID

enum class ClipboardScope { UP_TO_HERE, ENTIRE_DOCUMENT }

sealed interface ClipboardCopyResult {
    data class Copied(val byteCount: Int) : ClipboardCopyResult
    data object Empty : ClipboardCopyResult
    data class TooLarge(val byteCount: Int, val maxBytes: Int) : ClipboardCopyResult
    data class Failed(val reason: String) : ClipboardCopyResult
}

fun interface ClipboardWriter {
    fun write(label: String, text: String): ClipboardCopyResult
}

class AndroidClipboardWriter(private val context: Context) : ClipboardWriter {
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    override fun write(label: String, text: String): ClipboardCopyResult {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val byteCount = bytes.size
        if (byteCount > MAX_CLIPBOARD_EXPORT_BYTES) {
            return ClipboardCopyResult.TooLarge(byteCount, MAX_CLIPBOARD_EXPORT_BYTES)
        }
        val direct = byteCount <= INLINE_CLIPBOARD_BYTES
        var staged: File? = null
        return try {
            val clip = if (direct) {
                ClipData.newPlainText(label, text)
            } else {
                val token = UUID.randomUUID().toString().replace("-", "")
                staged = ClipboardTextProvider.writePayload(context, token, bytes)
                ClipData(label, arrayOf("text/plain"), ClipData.Item(ClipboardTextProvider.uri(token)))
            }
            clipboard.setPrimaryClip(clip)
            ClipboardTextProvider.deletePayloadsExcept(context, staged)
            ClipboardCopyResult.Copied(byteCount)
        } catch (_: SecurityException) {
            staged?.delete()
            ClipboardCopyResult.Failed("Clipboard unavailable")
        } catch (_: RuntimeException) {
            staged?.delete()
            ClipboardCopyResult.Failed("Clipboard unavailable")
        }
    }
}

data class BookTextSnapshot(
    val title: String,
    val editionId: String,
    val canonicalSha256: String,
    val canonicalText: String
)

data class StoryBibleSnapshot(
    val title: String,
    val editionId: String,
    val canonicalSha256: String,
    val boundaryMapper: BoundaryMapper,
    val facts: List<SpoilerFact>
)

class AskClipboardDataSource(
    private val dao: StoryGlassDao,
    private val imports: EpubImportCoordinator,
    private val bundles: StoryBundleRepository
) {
    suspend fun bookText(bookId: String): BookTextSnapshot? {
        val edition = dao.importedEditionForBook(bookId) ?: return null
        val book = dao.book(bookId) ?: return null
        val canonical = imports.canonicalText(bookId) ?: return null
        if (canonical.length != edition.canonicalLength) return null
        return BookTextSnapshot(book.title, edition.editionId, edition.canonicalSha256, canonical)
    }

    suspend fun storyBible(bookId: String): StoryBibleSnapshot? {
        val edition = dao.importedEditionForBook(bookId) ?: return null
        val book = dao.book(bookId) ?: return null
        val context = bundles.validatedContext(bookId) ?: return null
        if (context.editionId != edition.editionId) return null
        return StoryBibleSnapshot(
            book.title, edition.editionId, edition.canonicalSha256,
            context.boundaryMapper, context.facts
        )
    }
}

class AskClipboardExporter(
    private val writer: ClipboardWriter,
    private val bookText: suspend (String) -> BookTextSnapshot?,
    private val storyBible: suspend (String) -> StoryBibleSnapshot?,
    private val maxExportBytes: Int = MAX_CLIPBOARD_EXPORT_BYTES
) {
    suspend fun copyBookText(bookId: String, scope: ClipboardScope, canonicalOffset: Int): ClipboardCopyResult {
        val snapshot = bookText(bookId) ?: return ClipboardCopyResult.Failed("Book text unavailable")
        val offset = canonicalOffset.coerceIn(0, snapshot.canonicalText.length)
        if (!snapshot.canonicalText.isUtf16Boundary(offset)) {
            return ClipboardCopyResult.Failed("Current location is not on a text boundary")
        }
        val selected = when (scope) {
            ClipboardScope.UP_TO_HERE -> snapshot.canonicalText.substring(0, offset)
            ClipboardScope.ENTIRE_DOCUMENT -> snapshot.canonicalText
        }
        if (selected.isEmpty()) return ClipboardCopyResult.Empty
        return writeBounded("StoryGlass book text", format(
            "STORYGLASS_BOOK_TEXT_V1", snapshot.title, snapshot.editionId, snapshot.canonicalSha256,
            scope, if (scope == ClipboardScope.UP_TO_HERE) "Canonical UTF-16 range: [0, $offset)" else null,
            selected
        ))
    }

    suspend fun copyStoryBible(bookId: String, scope: ClipboardScope, canonicalOffset: Int): ClipboardCopyResult {
        val snapshot = storyBible(bookId) ?: return ClipboardCopyResult.Failed("Authenticated Story Bible unavailable")
        val boundary = snapshot.boundaryMapper.revealSequenceAt(canonicalOffset.coerceAtLeast(0))
        val selected = when (scope) {
            ClipboardScope.UP_TO_HERE -> snapshot.facts.filter { it.revealSequence <= boundary }
            ClipboardScope.ENTIRE_DOCUMENT -> snapshot.facts
        }.sortedBy(SpoilerFact::revealSequence)
        if (selected.isEmpty()) return ClipboardCopyResult.Empty
        return writeBounded("StoryGlass Story Bible", format(
            "STORYGLASS_AUTHENTICATED_FACTS_V1", snapshot.title, snapshot.editionId,
            snapshot.canonicalSha256, scope,
            if (scope == ClipboardScope.UP_TO_HERE) "Reveal boundary: $boundary" else null,
            selected.joinToString("\n") { "- ${it.safeText}" }
        ))
    }

    private fun writeBounded(label: String, text: String): ClipboardCopyResult {
        val byteCount = text.toByteArray(Charsets.UTF_8).size
        if (byteCount > maxExportBytes) {
            return ClipboardCopyResult.TooLarge(byteCount, maxExportBytes)
        }
        return writer.write(label, text)
    }

    private fun format(
        marker: String,
        title: String,
        editionId: String,
        canonicalSha256: String,
        scope: ClipboardScope,
        boundary: String?,
        body: String
    ): String = buildString {
        appendLine(marker)
        appendLine("Title: ${title.metadataValue()}")
        appendLine("Edition ID: ${editionId.metadataValue()}")
        appendLine("Canonical SHA-256: ${canonicalSha256.metadataValue()}")
        appendLine("Scope: ${scope.name}")
        boundary?.let(::appendLine)
        appendLine()
        appendLine(body)
        append("END_$marker")
    }

    private fun String.metadataValue(): String = replace(Regex("[\\u0000-\\u001f\\u007f]+"), " ").trim()

    private fun String.isUtf16Boundary(offset: Int): Boolean =
        offset <= 0 || offset >= length || !(this[offset - 1].isHighSurrogate() && this[offset].isLowSurrogate())
}

const val INLINE_CLIPBOARD_BYTES = 512 * 1024
const val MAX_CLIPBOARD_EXPORT_BYTES = 64 * 1024 * 1024
