package com.storyglass.narration.reader

import java.util.regex.Pattern

data class CanonicalParagraph(val start: Int, val endExclusive: Int, val text: String) {
    init { require(start >= 0 && endExclusive >= start && text.length == endExclusive - start) }
    fun contains(offset: Int) = offset in start until endExclusive.coerceAtLeast(start + 1)
}

data class CanonicalAnchor(val offset: Int) { init { require(offset >= 0) } }

object CanonicalParagraphs {
    private val delimiter = Pattern.compile("\\n\\s*\\n")
    fun from(text: String): List<CanonicalParagraph> {
        if (text.isEmpty()) return listOf(CanonicalParagraph(0, 0, ""))
        val result = mutableListOf<CanonicalParagraph>()
        var start = 0
        // One matcher per book avoids copying the entire input for every
        // paragraph through Kotlin Regex.findAll's MatchResult.next on Android.
        val matcher = delimiter.matcher(text)
        while (matcher.find()) {
            val end = matcher.start()
            if (end > start) result += CanonicalParagraph(start, end, text.substring(start, end))
            start = matcher.end()
        }
        if (start < text.length) result += CanonicalParagraph(start, text.length, text.substring(start))
        return result.ifEmpty { listOf(CanonicalParagraph(0, text.length, text)) }
    }

    fun indexFor(paragraphs: List<CanonicalParagraph>, offset: Int): Int {
        val target = offset.coerceAtLeast(0)
        val found = paragraphs.binarySearch { paragraph ->
            when { target < paragraph.start -> 1; target >= paragraph.endExclusive -> -1; else -> 0 }
        }
        return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
    }
}

object ReaderChromeContract {
    const val TOP_DP = 56
    const val BOTTOM_DP = 64
    const val TOTAL_DP = 120
    const val MIN_TARGET_DP = 48
}
