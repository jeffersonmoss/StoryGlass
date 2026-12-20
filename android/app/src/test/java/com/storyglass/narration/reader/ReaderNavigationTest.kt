package com.storyglass.narration.reader

import com.storyglass.narration.importer.EstimatedPageIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderNavigationTest {
    @Test fun `progress cycles location percentage page hidden and back when pages are available`() {
        assertEquals(ReaderProgressMode.PERCENTAGE,
            ReaderProgressPresentation.next(ReaderProgressMode.LOCATION, pageAvailable = true))
        assertEquals(ReaderProgressMode.PAGE,
            ReaderProgressPresentation.next(ReaderProgressMode.PERCENTAGE, pageAvailable = true))
        assertEquals(ReaderProgressMode.HIDDEN,
            ReaderProgressPresentation.next(ReaderProgressMode.PAGE, pageAvailable = true))
        assertEquals(ReaderProgressMode.LOCATION,
            ReaderProgressPresentation.next(ReaderProgressMode.HIDDEN, pageAvailable = true))
    }

    @Test fun `progress skips unavailable page and returns hidden progress to location`() {
        assertEquals(ReaderProgressMode.PERCENTAGE,
            ReaderProgressPresentation.next(ReaderProgressMode.LOCATION, pageAvailable = false))
        assertEquals(ReaderProgressMode.HIDDEN,
            ReaderProgressPresentation.next(ReaderProgressMode.PERCENTAGE, pageAvailable = false))
        assertEquals(ReaderProgressMode.HIDDEN,
            ReaderProgressPresentation.next(ReaderProgressMode.PAGE, pageAvailable = false))
        assertEquals(ReaderProgressMode.LOCATION,
            ReaderProgressPresentation.next(ReaderProgressMode.HIDDEN, pageAvailable = false))
    }

    @Test fun `progress mode names stay compatible with persisted values`() {
        assertEquals(listOf("PERCENTAGE", "LOCATION", "PAGE", "HIDDEN"),
            ReaderProgressMode.values().map { it.name })
    }

    @Test fun `labels are bounded and exact location remains primary coordinate`() {
        assertEquals("25%", ReaderProgressPresentation.label(ReaderProgressMode.PERCENTAGE, 250, 1_000, "2"))
        assertEquals("0%", ReaderProgressPresentation.label(ReaderProgressMode.PERCENTAGE, -1, 1_000, "2"))
        assertEquals("100%", ReaderProgressPresentation.label(ReaderProgressMode.PERCENTAGE, 1_001, 1_000, "2"))
        assertEquals(0, ReaderProgressPresentation.percent(99, 0))
        assertEquals("Location 12,345", ReaderProgressPresentation.label(ReaderProgressMode.LOCATION, 12_345, 20_000, "42"))
        assertEquals("Page 42", ReaderProgressPresentation.label(ReaderProgressMode.PAGE, 12_345, 20_000, "42"))
        assertEquals("", ReaderProgressPresentation.label(ReaderProgressMode.HIDDEN, 12_345, 20_000, "42"))
        assertEquals("Reading progress hidden. Tap to show location",
            ReaderProgressPresentation.contentDescription(ReaderProgressMode.HIDDEN, ""))
        assertEquals("Reading progress Location 12,345. Tap for next display",
            ReaderProgressPresentation.contentDescription(ReaderProgressMode.LOCATION, "Location 12,345"))
        assertEquals(42, ReaderDirectNavigation.location("42", 100))
        assertEquals(42, ReaderDirectNavigation.location(" 4,2 ", 100))
        assertNull(ReaderDirectNavigation.location("101", 100))
    }

    @Test fun `estimated pages use three hundred forty four words and navigate to exact word start`() {
        assertEquals(344, EstimatedPageIndex.WORDS_PER_PAGE)
        val words = (1..689).joinToString(" ") { "word$it" }
        val index = EstimatedPageIndex.from(words)
        assertTrue(index.estimated)
        assertEquals(listOf("1", "2", "3"), index.pages.map { it.label })
        assertEquals(words.indexOf("word345"), index.offsetFor("2"))
        assertEquals(words.indexOf("word689"), index.offsetFor("3"))
    }

    @Test fun `actions position summary includes totals and percentage`() {
        val words = (1..1_000).joinToString(" ") { "word$it" }
        val pages = EstimatedPageIndex.from(words)
        val offset = pages.offsetFor("2")!!
        val summary = ReaderPositionPresentation.summary(offset, words.length, pages)

        assertEquals("Location ${String.format(java.util.Locale.US, "%,d", offset)} of ${String.format(java.util.Locale.US, "%,d", words.length)}", summary.location)
        assertEquals("Page 2 of 3 pages", summary.page)
        assertEquals("${ReaderProgressPresentation.percent(offset, words.length)}% through", summary.percentage)
    }

    @Test fun `search is case insensitive bounded and returns exact offsets`() {
        val text = "Alpha beta. Another ALPHA beta. No match here."
        val result = ReaderBookSearch.find(text, "alpha beta")
        assertFalse(result.truncated)
        assertEquals(listOf(0, text.indexOf("ALPHA")), result.matches.map { it.canonicalOffset })
        assertTrue(result.matches.all { "alpha" in it.snippet.lowercase() })
        assertTrue(ReaderBookSearch.find(text, "missing").matches.isEmpty())
    }
}
