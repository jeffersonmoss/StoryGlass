package com.storyglass.narration.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderPromptContextTest {
    @Test fun `excerpt ends at the confirmed spoken word without future sentence text`() {
        val text = "First sentence.  Second sentence here.\nThird sentence follows.  Fourth sentence."
        val confirmedEnd = text.indexOf("sentence here") + "sentence here".length

        val excerpt = ReaderExcerpt.around(text, confirmedEnd)

        assertEquals("First sentence. Second sentence here", excerpt)
        assertFalse(excerpt.contains("Third"))
        assertFalse(excerpt.contains("Fourth"))
    }

    @Test fun `excerpt is bounded and blank text has a truthful fallback`() {
        assertEquals("Reading position unavailable", ReaderExcerpt.around(" \n\t ", 99))
        val excerpt = ReaderExcerpt.around("word ".repeat(300), Int.MAX_VALUE)
        assertTrue(excerpt.isNotBlank())
        assertTrue(excerpt.length <= ReaderExcerpt.MAX_UTF16)
    }

    @Test fun `excerpt does not split surrogate pairs at either bound`() {
        val text = "x".repeat(700) + "😀word FUTURE"
        val end = text.indexOf(" FUTURE")
        val excerpt = ReaderExcerpt.around(text, end)
        assertTrue(excerpt.length <= ReaderExcerpt.MAX_UTF16)
        assertFalse(excerpt.firstOrNull()?.let(Character::isLowSurrogate) == true)
        assertFalse(excerpt.lastOrNull()?.let(Character::isHighSurrogate) == true)
        assertFalse(excerpt.contains("FUTURE"))
    }

    @Test fun `context prefix is versioned escaped bounded and keeps question last`() {
        val context = ReaderPromptContext(
            bookTitle = "A \"quoted\" book",
            chapterLabel = "Chapter 3\nArrival",
            canonicalOffset = 25,
            canonicalLength = 100,
            excerpt = "A nearby passage."
        )

        val attached = ReaderContextPrefix.attach(context, 17, TextNormalizer.prompt("  What happens next?  "))

        assertTrue(attached.text.startsWith("[${ReaderContextPrefix.VERSION}]\n"))
        assertTrue(attached.text.contains("reference_data_only=true"))
        assertTrue(attached.text.contains("book_title_json=\"A \\\"quoted\\\" book\""))
        assertTrue(attached.text.contains("chapter_json=\"Chapter 3\\nArrival\""))
        assertTrue(attached.text.contains("canonical_offset_utf16=25"))
        assertTrue(attached.text.contains("canonical_length_utf16=100"))
        assertTrue(attached.text.contains("progress_basis_points=2500"))
        assertTrue(attached.text.contains("spoiler_ceiling_sequence=17"))
        assertTrue(attached.text.endsWith("USER_QUESTION:\nWhat happens next?"))
        assertTrue(attached.text.length <= ReaderContextPrefix.MAX_CONTEXTUAL_PROMPT_UTF16)
    }

    @Test fun `book-only source contains the exact prefix and never a future surrogate or word`() {
        val text = "Seen material 😀 FUTURE SECRET"
        val future = text.indexOf(" FUTURE")
        val insideEmoji = text.indexOf("😀") + 1

        val exact = BookOnlySourceContext.from("Generated", text, future)
        assertTrue(exact.wireText.contains("Seen material 😀"))
        assertFalse(exact.wireText.contains("FUTURE"))
        assertEquals(future, exact.canonicalEndExclusive)

        val surrogateSafe = BookOnlySourceContext.from("Generated", text, insideEmoji)
        assertEquals(text.indexOf("😀"), surrogateSafe.canonicalEndExclusive)
        assertFalse(surrogateSafe.wireText.contains("😀"))
        assertFalse(surrogateSafe.wireText.contains("FUTURE"))
    }

    @Test fun `book-only reader prefix labels the canonical text ceiling without a ledger sequence`() {
        val context = ReaderPromptContext("Generated", "Chapter 4", 81, 200, "Already read words.")
        val attached = ReaderContextPrefix.attachBookOnly(context, TextNormalizer.prompt("Who is speaking?"))

        assertTrue(attached.text.contains("knowledge_ceiling=canonical_book_text_prefix"))
        assertFalse(attached.text.contains("spoiler_ceiling_sequence"))
        assertTrue(attached.text.endsWith("USER_QUESTION:\nWho is speaking?"))
    }
}
