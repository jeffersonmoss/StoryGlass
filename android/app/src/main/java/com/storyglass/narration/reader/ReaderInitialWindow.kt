package com.storyglass.narration.reader

/**
 * A bounded first-reader preview. Paragraph offsets remain offsets in the verified canonical
 * edition, so highlights, session locations, and navigation do not need translation.
 */
data class ReaderInitialWindow(
    val paragraphs: List<CanonicalParagraph>,
    val startCanonicalOffset: Int,
    val endCanonicalOffsetExclusive: Int,
    val targetCanonicalOffset: Int,
    val requestedStartCanonicalOffset: Int,
    val requestedEndCanonicalOffsetExclusive: Int
) {
    init {
        require(startCanonicalOffset >= 0)
        require(endCanonicalOffsetExclusive >= startCanonicalOffset)
        require(targetCanonicalOffset >= 0)
        require(requestedStartCanonicalOffset >= 0)
        require(requestedEndCanonicalOffsetExclusive >= requestedStartCanonicalOffset)
        require(paragraphs.zipWithNext().all { (first, second) -> first.endExclusive <= second.start })
    }
}

/**
 * Produces only the paragraphs surrounding [savedCanonicalOffset]. It deliberately scans from
 * the closest preceding paragraph boundary, rather than materializing every paragraph first.
 */
object ReaderInitialWindowBuilder {
    const val DEFAULT_RADIUS_DIVISOR = 100

    fun around(
        canonicalText: String,
        savedCanonicalOffset: Int,
        canonicalLength: Int = canonicalText.length,
        radiusDivisor: Int = DEFAULT_RADIUS_DIVISOR
    ): ReaderInitialWindow {
        require(canonicalLength == canonicalText.length)
        require(radiusDivisor > 0)
        val target = savedCanonicalOffset.coerceIn(0, canonicalLength)
        if (canonicalText.isEmpty()) {
            return ReaderInitialWindow(
                paragraphs = listOf(CanonicalParagraph(0, 0, "")),
                startCanonicalOffset = 0,
                endCanonicalOffsetExclusive = 0,
                targetCanonicalOffset = 0,
                requestedStartCanonicalOffset = 0,
                requestedEndCanonicalOffsetExclusive = 0
            )
        }

        val radius = (canonicalLength / radiusDivisor).coerceAtLeast(1)
        val requestedStart = (target - radius).coerceAtLeast(0)
        val requestedEnd = (target + radius).coerceAtMost(canonicalLength)
        var cursor = paragraphStartAtOrBefore(canonicalText, requestedStart)
        val paragraphs = mutableListOf<CanonicalParagraph>()
        while (cursor < canonicalText.length) {
            val delimiter = nextDelimiter(canonicalText, cursor)
            val end = delimiter?.start ?: canonicalText.length
            if (end > cursor) {
                paragraphs += CanonicalParagraph(cursor, end, canonicalText.substring(cursor, end))
                if (end >= requestedEnd) break
            }
            if (delimiter == null) break
            cursor = delimiter.endExclusive
        }

        // The full parser has the same fallback for delimiter-only input.
        if (paragraphs.isEmpty()) paragraphs += CanonicalParagraph(0, canonicalText.length, canonicalText)
        return ReaderInitialWindow(
            paragraphs = paragraphs,
            startCanonicalOffset = paragraphs.first().start,
            endCanonicalOffsetExclusive = paragraphs.last().endExclusive,
            targetCanonicalOffset = target,
            requestedStartCanonicalOffset = requestedStart,
            requestedEndCanonicalOffsetExclusive = requestedEnd
        )
    }

    private data class Delimiter(val start: Int, val endExclusive: Int)

    /** Mirrors the greedy `\\n\\s*\\n` delimiter used by [CanonicalParagraphs]. */
    private fun nextDelimiter(text: String, from: Int): Delimiter? {
        var index = from.coerceIn(0, text.length)
        while (index < text.length) {
            if (text[index] != '\n') {
                index++
                continue
            }
            var cursor = index + 1
            var lastNewline = -1
            while (cursor < text.length && isCanonicalDelimiterWhitespace(text[cursor])) {
                if (text[cursor] == '\n') lastNewline = cursor
                cursor++
            }
            if (lastNewline >= 0) return Delimiter(index, lastNewline + 1)
            index = cursor
        }
        return null
    }

    /** Finds the same containing paragraph as [CanonicalParagraphs.indexFor], without a full scan. */
    private fun paragraphStartAtOrBefore(text: String, offset: Int): Int {
        var before = offset.coerceIn(0, text.length)
        while (true) {
            val delimiter = previousDelimiterEndingAtOrBefore(text, before) ?: return 0
            if (delimiter.endExclusive < text.length) return delimiter.endExclusive
            // A final delimiter has no following paragraph; use the preceding real paragraph.
            before = delimiter.start
        }
    }

    private fun previousDelimiterEndingAtOrBefore(text: String, beforeExclusive: Int): Delimiter? {
        var cursor = beforeExclusive.coerceIn(0, text.length)
        while (cursor > 0) {
            val newline = text.lastIndexOf('\n', cursor - 1)
            if (newline < 0) return null
            var runStart = newline
            while (runStart > 0 && isCanonicalDelimiterWhitespace(text[runStart - 1])) runStart--
            var runEnd = newline + 1
            while (runEnd < text.length && isCanonicalDelimiterWhitespace(text[runEnd])) runEnd++
            val firstNewline = text.indexOf('\n', runStart)
            val lastNewline = text.lastIndexOf('\n', runEnd - 1)
            if (firstNewline >= 0 && firstNewline != lastNewline) {
                val delimiter = Delimiter(firstNewline, lastNewline + 1)
                if (delimiter.endExclusive <= beforeExclusive) return delimiter
            }
            cursor = runStart
        }
        return null
    }

    /** Kotlin's default `Regex("\\s")` follows Java's ASCII whitespace class. */
    private fun isCanonicalDelimiterWhitespace(character: Char): Boolean = character == ' ' ||
        character == '\t' || character == '\n' || character == '\r' ||
        character == '\u000B' || character == '\u000C'
}
