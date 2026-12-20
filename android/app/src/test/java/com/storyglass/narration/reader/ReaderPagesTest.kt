package com.storyglass.narration.reader

import com.storyglass.narration.importer.*
import org.junit.Assert.*
import org.junit.Test

class ReaderPagesTest {
    @Test fun italicsClipAtBothEdgesAndLeaveSelectionOffsetsIntact() {
        val styled = readerStyledText("abc def", 10, listOf(CanonicalItalicSpan(0, 10),
            CanonicalItalicSpan(10, 12), CanonicalItalicSpan(14, 20)))
        assertEquals("abc def", styled.text)
        assertEquals(listOf(0 to 2, 4 to 7), styled.spanStyles.map { it.start to it.end })
        assertEquals(1, styled.subSequence(1, 5).spanStyles.first().end)
    }

    private fun pages(text: String, start: Int = 0, width: Int = 12) =
        ReaderPages(text, start) { segment, backwards, _ ->
            if (backwards) segment.length - width else width
        }

    @Test fun arbitraryStartAndRepeatedTurnBackKeepTheExactScreen() {
        val text = "one two three four five six seven eight nine ten ".repeat(300)
        val p = pages(text, 16)
        val initial = p.page
        assertEquals(14, initial.start)
        repeat(80) { assertTrue(p.turn(true)) }
        repeat(80) { assertTrue(p.turn(false)) }
        assertEquals(initial, p.page)
        assertTrue(p.turn(false))
        assertTrue(p.turn(true))
        assertEquals(initial, p.page)
    }

    @Test fun movingAcrossEveryPageVisitsAllNonWhitespaceCodePointsOnce() {
        val text = (" A 😺 e\u0301 delta 👀!\n\n\tEnd of paragraph.\n".repeat(500))
        val p = pages(text, width = 9)
        val visited = StringBuilder()
        do {
            val page = p.page
            assertTrue(page.start < page.end)
            assertFalse(text[page.start].isLowSurrogate())
            assertFalse(text[page.end-1].isHighSurrogate())
            visited.append(text.substring(page.start, page.end))
        } while (p.turn(true))
        assertEquals(text.filterNot(Char::isWhitespace), visited.toString().filterNot(Char::isWhitespace))
        assertFalse(p.turn(true))
        val initial = pages("x😺yz", 2, 1)
        assertEquals(ReaderLeaf(1, 3), initial.page)
    }

    @Test fun seekAndFollowUseCanonicalRangesAndStopAtBookEdges() {
        val text = "one two six ten ".repeat(800)
        var longest = 0
        val pages = ReaderPages(text, 0) { window, back, _ ->
            longest = maxOf(longest, window.length)
            if (back) window.length - 12 else 12
        }
        assertFalse(pages.turn(false))
        val home = pages.page
        pages.seek(6, follow = true)
        assertEquals(home, pages.page)
        pages.seek(12, follow = true)
        assertEquals(12, pages.page.start)
        assertTrue(pages.turn(false))
        assertEquals(home, pages.page)
        pages.seek(8002)
        assertEquals(8000, pages.page.start)
        pages.seek(text.length)
        assertFalse(pages.turn(true))
        assertEquals(4096, longest)
        assertEquals(ReaderLeaf(0,0), pages("").page)
        assertFalse(pages("  ").turn(true))
    }

    @Test fun fullMeasurementWindowPreservesWordsAndEndSeekPreservesHistory() {
        val text = "elephants ".repeat(830)
        val p = pages(text, width = 24000)
        assertEquals(4090, p.page.end)
        assertTrue(p.turn(true))
        val middle = p.page
        assertTrue(p.turn(true))
        p.seek(text.length)
        assertTrue(p.turn(false))
        assertEquals(middle, p.page)
        val fromEnd = pages(text, start = text.length, width = 24000)
        assertTrue(text.startsWith("elephants", fromEnd.page.start))
    }

    @Test fun indexLookupPreservesTiesDelimitersAndEdgeSemantics() {
        val pages = PageIndex(listOf(EditionPage(4,"A"), EditionPage(4,"B"), EditionPage(20,"C")), false)
        val chapters = ChapterIndex(listOf(EditionChapter(30, "Two"), EditionChapter(2, "One")))
        assertNull(pages.at(3))
        assertEquals("B", pages.at(4)?.label)
        assertEquals("B", pages.at(19)?.label)
        assertEquals("C", pages.at(Int.MAX_VALUE)?.label)
        assertNull(chapters.at(0))
        assertEquals("One", chapters.at(2)?.label)
        assertEquals("Two", chapters.at(30)?.label)
        val lines = CanonicalParagraphs.from("a\n\nbb\n\nc")
        assertEquals(0, CanonicalParagraphs.indexFor(lines, 1))
        assertEquals(1, CanonicalParagraphs.indexFor(lines, 6))
        assertEquals(2, CanonicalParagraphs.indexFor(lines, 10))
        val word = "a".repeat(30000)
        assertEquals(LocalWordBounds(0, word.length), CanonicalViewportMath.localWordBounds(word, 15000))
    }
}
