package com.storyglass.narration.reader

object CanonicalWordIndex {
    fun startAt(text: String, utf16Offset: Int): Int? {
        if (text.isEmpty()) return null
        var at = utf16Offset.coerceIn(0, text.length - 1)
        if (Character.isLowSurrogate(text[at]) && at > 0 && Character.isHighSurrogate(text[at - 1])) at--
        if (!isWordAt(text, at)) return null
        var start = at
        while (start > 0) {
            val previous = text.offsetByCodePoints(start, -1)
            if (!isWordAt(text, previous)) break
            start = previous
        }
        return start
    }

    fun previous(text: String, utf16Offset: Int): Int? {
        var at = (utf16Offset - 1).coerceAtMost(text.lastIndex)
        while (at >= 0 && !isWordAt(text, at)) at--
        if (at < 0) return null
        return startAt(text, at)
    }

    fun next(text: String, utf16Offset: Int): Int? {
        var at = utf16Offset.coerceAtLeast(0)
        while (at < text.length && isWordAt(text, at)) at = text.offsetByCodePoints(at, 1)
        while (at < text.length && !isWordAt(text, at)) at = text.offsetByCodePoints(at, 1)
        return at.takeIf { it < text.length }
    }

    internal fun endFromStart(text: String, start: Int): Int {
        var end = start
        while (end < text.length && isWordAt(text, end)) end = text.offsetByCodePoints(end, 1)
        return end
    }

    private fun isWordAt(text: String, offset: Int): Boolean {
        val codePoint = text.codePointAt(offset)
        if (Character.isLetterOrDigit(codePoint) || codePoint == '\''.code || codePoint == '\u2019'.code) return true
        return when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.CONNECTOR_PUNCTUATION.toInt() -> true
            else -> false
        }
    }
}
