package com.storyglass.narration.core

data class Segment(val text: String, val canonicalStart: Int)
data class WordRange(val start: Int, val endExclusive: Int)

enum class NarrationBackend { INSTALLED_EMBEDDED, GEMINI_EXPRESSIVE }

object ProductionNarrationAvailability {
    fun available(backend: NarrationBackend): Boolean = backend == NarrationBackend.INSTALLED_EMBEDDED
}

object SpeedSetting {
    // One twentieth is exactly one 0.05× adjustment.
    const val MIN = 10
    const val MAX = 60
    const val DEFAULT = 20
    fun normalize(value: Int?) = (value ?: DEFAULT).coerceIn(MIN, MAX)
    fun step(value: Int, delta: Int) = normalize(value + delta)
    fun fromLegacyTenths(value: Int) = value.coerceIn(MIN / 2, MAX / 2) * 2
    fun multiplier(value: Int) = normalize(value) / 20f
    fun label(value: Int) = "%.2fx".format(multiplier(value))
}

object OffsetMapper {
    private val word = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)?")

    fun words(segment: Segment): List<WordRange> = word.findAll(segment.text).map {
        WordRange(segment.canonicalStart + it.range.first, segment.canonicalStart + it.range.last + 1)
    }.toList()

    fun estimatedWord(segment: Segment, positionMs: Long, durationMs: Long): WordRange? {
        val words = words(segment)
        if (words.isEmpty()) return null
        val fraction = if (durationMs <= 0) 0.0 else positionMs.coerceIn(0, durationMs).toDouble() / durationMs
        return words[(fraction * words.size).toInt().coerceAtMost(words.lastIndex)]
    }

    fun canonicalOffset(segment: Segment, positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return segment.canonicalStart
        val fraction = positionMs.coerceIn(0L, durationMs).toDouble() / durationMs
        return (segment.canonicalStart + (segment.text.length * fraction).toInt())
            .coerceIn(segment.canonicalStart, segment.canonicalStart + segment.text.length)
    }

    fun segmentForCanonical(offset: Int, segments: List<Segment>): Int {
        if (segments.isEmpty()) return 0
        return segments.indexOfLast { it.canonicalStart <= offset }.coerceAtLeast(0)
    }

    fun positionForCanonical(offset: Int, segment: Segment, durationMs: Long): Long {
        if (durationMs <= 0L || segment.text.isEmpty()) return 0L
        val local = (offset - segment.canonicalStart).coerceIn(0, segment.text.length)
        return (durationMs * (local.toDouble() / segment.text.length)).toLong().coerceIn(0L, durationMs)
    }
}

object PlaybackMath {
    const val REWIND_MS = 10_000L
    fun rewind(positionMs: Long) = (positionMs - REWIND_MS).coerceAtLeast(0)
}

data class SyntheticPage(val start: Int, val endExclusive: Int)

object PageMapper {
    fun pageFor(offset: Int, pages: List<SyntheticPage>): Int =
        pages.indexOfFirst { offset in it.start until it.endExclusive }
            .let { if (it >= 0) it else pages.lastIndex.coerceAtLeast(0) }
}
