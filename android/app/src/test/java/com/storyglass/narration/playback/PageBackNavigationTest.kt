package com.storyglass.narration.playback

import com.storyglass.narration.importer.EditionPage
import com.storyglass.narration.importer.EstimatedPageIndex
import com.storyglass.narration.importer.PageIndex
import org.junit.Assert.assertEquals
import org.junit.Test

class PageBackNavigationTest {
    @Test fun pageStartMovesToThePreviousPageAndBookStartStaysAtZero() {
        val pages = PageIndex(
            listOf(EditionPage(0, "1"), EditionPage(100, "2"), EditionPage(220, "3")),
            estimated = false
        )

        assertEquals(0, PageBackNavigation.target(0, pages, 300))
        assertEquals(0, PageBackNavigation.target(100, pages, 300))
        assertEquals(100, PageBackNavigation.target(220, pages, 300))
        assertEquals(100, PageBackNavigation.target(299, pages, 300))
    }

    @Test fun missingPageMetadataUsesTheThreeHundredFortyFourWordContract() {
        val text = (1..700).joinToString(" ") { "word$it" }
        val estimated = EstimatedPageIndex.from(text)

        assertEquals(344, EstimatedPageIndex.WORDS_PER_PAGE)
        assertEquals(estimated.pages[1].canonicalStart, PageBackNavigation.target(
            text.indexOf("word690"), text, pageIndex = null
        ))
        assertEquals(0, PageBackNavigation.target(0, text, pageIndex = null))
    }
}
