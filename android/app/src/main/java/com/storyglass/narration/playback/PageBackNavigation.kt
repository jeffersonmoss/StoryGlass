package com.storyglass.narration.playback

import com.storyglass.narration.importer.EstimatedPageIndex
import com.storyglass.narration.importer.PageIndex

/** Resolves the media-session forward action to the start of the preceding displayed page. */
object PageBackNavigation {
    fun target(currentOffset: Int, canonicalText: String, pageIndex: PageIndex?): Int =
        target(currentOffset, pageIndex ?: EstimatedPageIndex.from(canonicalText), canonicalText.length)

    fun target(currentOffset: Int, pageIndex: PageIndex, canonicalLength: Int): Int {
        val offset = currentOffset.coerceIn(0, canonicalLength.coerceAtLeast(0))
        val currentPage = pageIndex.pages.indexOfLast { it.canonicalStart <= offset }
        return if (currentPage <= 0) 0 else pageIndex.pages[currentPage - 1].canonicalStart
            .coerceIn(0, canonicalLength.coerceAtLeast(0))
    }
}
