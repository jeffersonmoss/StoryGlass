package com.storyglass.narration.chat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskClipboardExportTest {
    private class RecordingWriter : ClipboardWriter {
        var calls = 0
        var text: String? = null
        override fun write(label: String, text: String): ClipboardCopyResult {
            calls++
            this.text = text
            return ClipboardCopyResult.Copied(text.toByteArray(Charsets.UTF_8).size)
        }
    }

    @Test fun bookUpToHereUsesExactUtf16HalfOpenBoundaryAndIdentity() = runBlocking {
        val writer = RecordingWriter()
        val canonical = "alpha 😀 omega"
        val offset = canonical.indexOf(" omega")
        val exporter = AskClipboardExporter(writer, {
            BookTextSnapshot("Fixture", "e".repeat(64), "c".repeat(64), canonical)
        }, { null })

        val result = exporter.copyBookText("book", ClipboardScope.UP_TO_HERE, offset)

        assertTrue(result is ClipboardCopyResult.Copied)
        val copied = requireNotNull(writer.text)
        assertTrue(copied.contains("Edition ID: ${"e".repeat(64)}"))
        assertTrue(copied.contains("Canonical UTF-16 range: [0, $offset)"))
        assertTrue(copied.contains("alpha 😀"))
        assertFalse(copied.contains("omega"))
        assertTrue(copied.endsWith("END_STORYGLASS_BOOK_TEXT_V1"))
    }

    @Test fun storyBibleScopeFiltersAuthenticatedFactsAtRevealBoundary() = runBlocking {
        val writer = RecordingWriter()
        val snapshot = StoryBibleSnapshot(
            "Fixture", "e".repeat(64), "c".repeat(64),
            BoundaryMapper(listOf(EditionBoundary(0, 1), EditionBoundary(10, 2), EditionBoundary(20, 3))),
            listOf(SpoilerFact(1, "first"), SpoilerFact(2, "second"), SpoilerFact(3, "third"))
        )
        val exporter = AskClipboardExporter(writer, { null }, { snapshot })

        exporter.copyStoryBible("book", ClipboardScope.UP_TO_HERE, 12)
        val bounded = requireNotNull(writer.text)
        assertTrue(bounded.contains("first") && bounded.contains("second"))
        assertFalse(bounded.contains("third"))

        exporter.copyStoryBible("book", ClipboardScope.ENTIRE_DOCUMENT, 0)
        assertTrue(requireNotNull(writer.text).contains("third"))
    }

    @Test fun oversizedAndUnavailableExportsFailClosedWithoutWriting() = runBlocking {
        val writer = RecordingWriter()
        val oversized = "x".repeat(129)
        val exporter = AskClipboardExporter(writer, {
            BookTextSnapshot("Fixture", "e".repeat(64), "c".repeat(64), oversized)
        }, { null }, maxExportBytes = 128)

        val tooLarge = exporter.copyBookText("book", ClipboardScope.ENTIRE_DOCUMENT, oversized.length)
        assertTrue(tooLarge is ClipboardCopyResult.TooLarge)
        assertEquals(0, writer.calls)

        val unavailable = AskClipboardExporter(writer, { null }, { null })
            .copyStoryBible("book", ClipboardScope.UP_TO_HERE, 0)
        assertTrue(unavailable is ClipboardCopyResult.Failed)
        assertEquals(0, writer.calls)
    }

    @Test fun splitSurrogateLocationFailsClosed() = runBlocking {
        val writer = RecordingWriter()
        val canonical = "a😀b"
        val exporter = AskClipboardExporter(writer, {
            BookTextSnapshot("Fixture", "e".repeat(64), "c".repeat(64), canonical)
        }, { null })
        val result = exporter.copyBookText("book", ClipboardScope.UP_TO_HERE, 2)
        assertTrue(result is ClipboardCopyResult.Failed)
        assertEquals(0, writer.calls)
    }
}
