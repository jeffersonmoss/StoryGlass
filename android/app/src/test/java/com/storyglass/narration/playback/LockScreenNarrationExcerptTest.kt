package com.storyglass.narration.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockScreenNarrationExcerptTest {
    @Test fun endsAtConfirmedWordAndNeverIncludesUpcomingText() {
        val text = "Alpha beta gamma FUTURE"
        val end = text.indexOf(" FUTURE")

        val excerpt = LockScreenNarrationExcerpt.from(text, end)

        assertEquals("Alpha beta gamma", excerpt)
        assertFalse(excerpt.contains("FUTURE"))
    }

    @Test fun boundedExcerptStartsAtAWordAndCollapsesWhitespace() {
        val words = (0..200).joinToString(" \n") { "word$it" }

        val excerpt = LockScreenNarrationExcerpt.from(words, words.length)

        assertTrue(excerpt.startsWith("…word"))
        assertFalse(excerpt.contains('\n'))
        assertTrue(excerpt.length <= LockScreenNarrationExcerpt.MAX_UTF16_CHARS + 1)
    }

    @Test fun doesNotSplitSurrogatePairsAtEitherBoundary() {
        val text = "📚 ".repeat(200) + "last 🙂 FUTURE"
        val end = text.indexOf(" FUTURE")

        val excerpt = LockScreenNarrationExcerpt.from(text, end)

        assertTrue(excerpt.endsWith("last 🙂"))
        assertFalse(excerpt.first().isLowSurrogate())
        assertFalse(excerpt.last().isHighSurrogate())
    }

    @Test fun emptyOrUnreachedTextProducesNothing() {
        assertEquals("", LockScreenNarrationExcerpt.from("", 10))
        assertEquals("", LockScreenNarrationExcerpt.from("not reached", 0))
    }

    @Test fun mediaLinesPutTheNewestBoundedTextOnTheSecondVisibleLine() {
        val text = (1..40).joinToString(" ") { "word$it" } + " FUTURE"
        val excerpt = LockScreenNarrationExcerpt.from(text, text.indexOf(" FUTURE"))

        val lines = LockScreenNarrationExcerpt.mediaLines(excerpt)

        assertTrue(lines.title.length <= LockScreenNarrationExcerpt.MAX_MEDIA_LINE_UTF16_CHARS + 1)
        assertTrue(lines.artist.length <= LockScreenNarrationExcerpt.MAX_MEDIA_LINE_UTF16_CHARS)
        assertTrue(lines.artist.endsWith("word40"))
        assertFalse(lines.title.contains("FUTURE"))
        assertFalse(lines.artist.contains("FUTURE"))
        assertFalse(lines.artist.first().isLowSurrogate())
    }
}
