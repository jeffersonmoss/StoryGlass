package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderInitialWindowTest {
    @Test fun `preview paragraphs retain full parser boundaries and global offsets`() {
        val text = buildString {
            append("Opening paragraph.\n\n")
            repeat(24) { append("Section $it has enough text for a bounded preview.\n\n") }
            append("Tail paragraph.")
        }
        val target = text.indexOf("Section 12")
        val window = ReaderInitialWindowBuilder.around(text, target, radiusDivisor = 20)
        val full = CanonicalParagraphs.from(text)

        val expected = full.filter { paragraph ->
            paragraph.start >= window.startCanonicalOffset &&
                paragraph.endExclusive <= window.endCanonicalOffsetExclusive
        }
        assertEquals(expected, window.paragraphs)
        assertTrue(window.paragraphs.any { it.contains(target) })
        assertTrue(window.paragraphs.size < full.size)
    }

    @Test fun `preview includes the real paragraph when its requested boundary is inside a separator`() {
        val text = "First paragraph.\n\n   \n\nSecond paragraph.\n\nThird paragraph."
        val separatorOffset = text.indexOf("   ")
        val window = ReaderInitialWindowBuilder.around(text, separatorOffset, radiusDivisor = 100)
        val full = CanonicalParagraphs.from(text)

        assertEquals(full.take(2), window.paragraphs)
        assertEquals(full[0].start, window.startCanonicalOffset)
    }

    @Test fun `preview preserves utf16 offsets and handles the end of a book`() {
        val text = "First \uD83D\uDCA1 paragraph.\n\nSecond paragraph.\n\n"
        val window = ReaderInitialWindowBuilder.around(text, text.length)
        val full = CanonicalParagraphs.from(text)

        assertEquals(listOf(full.last()), window.paragraphs)
        assertEquals(text.length, window.targetCanonicalOffset)
        assertEquals(full.last().start, window.startCanonicalOffset)
    }

    @Test fun `empty text has the same one empty paragraph as the full parser`() {
        val window = ReaderInitialWindowBuilder.around("", 0)
        assertEquals(CanonicalParagraphs.from(""), window.paragraphs)
        assertEquals(0, window.endCanonicalOffsetExclusive)
    }
}
