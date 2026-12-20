package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderModelsTest {
    @Test fun `paragraphs preserve canonical utf16 ranges`() {
        val text = "One \uD83D\uDCA1.\n\nSecond paragraph.\n\nThird."
        val paragraphs = CanonicalParagraphs.from(text)
        assertEquals("One \uD83D\uDCA1.", paragraphs[0].text)
        paragraphs.forEach { assertEquals(it.text, text.substring(it.start, it.endExclusive)) }
        assertEquals(1, CanonicalParagraphs.indexFor(paragraphs, text.indexOf("Second")))
        assertEquals(2, CanonicalParagraphs.indexFor(paragraphs, text.length))
    }
}
