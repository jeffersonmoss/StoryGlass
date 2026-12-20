package com.storyglass.narration.playback.sentence

class SentenceBoundaryIndex(text: String) {
    private val starts: IntArray = buildList {
        if (text.isNotEmpty()) add(0)
        text.forEachIndexed { index, char ->
            if (char in ".!?\u2026" && index + 1 < text.length) {
                var next = index + 1
                while (next < text.length && text[next].isWhitespace()) next++
                if (next < text.length && (isEmpty() || last() != next)) add(next)
            }
        }
    }.toIntArray()

    fun currentOrPrevious(offset: Int): Int = starts.lastOrNull { it <= offset } ?: 0
    fun strictlyPrevious(offset: Int): Int = starts.lastOrNull { it < offset } ?: 0
}

class PreviousSentenceChain {
    private var lastPressMs = Long.MIN_VALUE
    private var lastTarget = 0

    fun target(index: SentenceBoundaryIndex, confirmedOffset: Int, elapsedMs: Long): Int {
        val chained = lastPressMs != Long.MIN_VALUE && elapsedMs - lastPressMs in 0..WINDOW_MS
        val base = if (chained) lastTarget else confirmedOffset
        val currentStart = index.currentOrPrevious(base)
        val target = if (chained || base == currentStart) index.strictlyPrevious(currentStart) else currentStart
        lastPressMs = elapsedMs
        lastTarget = target
        return target
    }

    fun reset() { lastPressMs = Long.MIN_VALUE; lastTarget = 0 }

    companion object { const val WINDOW_MS = 4_000L }
}
