package com.storyglass.narration.playback

import java.util.regex.Pattern
import kotlin.math.abs

/** Media Previous and Next have one meaning each, independent of headset button layout. */
enum class HeadsetSkipPolicy(val words: Int) {
    BACK(-25), FORWARD(20);

    /** 150 words/minute when there is no trustworthy local word-to-audio mapping. */
    val fallbackMs: Long get() = words * 400L

    /** Anchor on the current word, or the next word in whitespace. Never scan a whole novel. */
    fun target(text: String, offset: Int): Int? {
        val at = offset.coerceIn(0, text.length)
        val base = maxOf(0, at - WINDOW)
        val limit = minOf(text.length, at + WINDOW)
        val matcher = word.matcher(text.substring(base, limit))
        // A ring of previous word starts is enough for Back. Forward stops at its target.
        val preceding = IntArray(-BACK.words)
        var before = 0
        var ahead = 0
        while (matcher.find()) {
            if (base + matcher.end() <= at) {
                preceding[before++ % preceding.size] = base + matcher.start()
            } else if (this == BACK) {
                break
            } else if (ahead++ == words) {
                return base + matcher.start()
            }
        }
        return when {
            this == BACK && before >= preceding.size -> preceding[before % preceding.size]
            this == BACK -> 0.takeIf { base == 0 }
            else -> text.length.takeIf { limit == text.length }
        }
    }

    internal val maximumMs: Long get() = 2 * abs(fallbackMs)

    /** Ignore a stranded or distant anchor instead of jumping across a missing passage. */
    fun acceptsAudioDelta(deltaMs: Long): Boolean =
        (deltaMs > 0) == (words > 0) && abs(deltaMs) in 1..maximumMs

    private companion object {
        const val WINDOW = 4096
        val word = Pattern.compile("""[\p{L}\p{Nd}][\p{L}\p{Nd}\p{M}'’‐‑-]*""")
    }
}
