package com.storyglass.narration.playback

/** Text already reached by narration, prepared for the system media card. */
object LockScreenNarrationExcerpt {
    const val MAX_UTF16_CHARS = 360
    const val MAX_MEDIA_LINE_UTF16_CHARS = 72

    data class MediaLines(val title: String, val artist: String)

    fun from(canonicalText: String, spokenEndExclusive: Int): String {
        if (canonicalText.isEmpty() || spokenEndExclusive <= 0) return ""
        var end = spokenEndExclusive.coerceIn(0, canonicalText.length)
        if (end in 1 until canonicalText.length &&
            Character.isHighSurrogate(canonicalText[end - 1]) &&
            Character.isLowSurrogate(canonicalText[end])) end--
        if (end <= 0) return ""

        var start = (end - MAX_UTF16_CHARS).coerceAtLeast(0)
        if (start in 1 until end &&
            Character.isLowSurrogate(canonicalText[start]) &&
            Character.isHighSurrogate(canonicalText[start - 1])) start++
        if (start > 0) {
            while (start < end && !canonicalText[start].isWhitespace()) start++
            while (start < end && canonicalText[start].isWhitespace()) start++
        }
        val excerpt = canonicalText.substring(start, end)
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (excerpt.isEmpty()) "" else if (start > 0) "…$excerpt" else excerpt
    }

    fun mediaLines(excerpt: String): MediaLines {
        val value = excerpt.trim()
        if (value.length <= MAX_MEDIA_LINE_UTF16_CHARS) {
            return MediaLines(value.ifEmpty { "StoryGlass" }, "StoryGlass · Just read")
        }
        val (newerStart, newer) = trailingLine(value)
        val (olderStart, olderRaw) = trailingLine(value.substring(0, newerStart).trimEnd())
        val older = if (olderStart > 0 && !olderRaw.startsWith('…')) "…$olderRaw" else olderRaw
        return MediaLines(older.ifEmpty { "StoryGlass · Just read" }, newer)
    }

    private fun trailingLine(value: String): Pair<Int, String> {
        if (value.length <= MAX_MEDIA_LINE_UTF16_CHARS) return 0 to value
        var start = value.length - MAX_MEDIA_LINE_UTF16_CHARS
        if (start > 0 && Character.isLowSurrogate(value[start]) &&
            Character.isHighSurrogate(value[start - 1])) start++
        val wordBoundary = (start until value.length).firstOrNull { value[it].isWhitespace() }
        if (wordBoundary != null && wordBoundary - start < MAX_MEDIA_LINE_UTF16_CHARS / 3) {
            start = wordBoundary + 1
        }
        return start to value.substring(start).trim()
    }
}
