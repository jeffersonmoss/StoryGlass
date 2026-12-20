package com.storyglass.narration.playback.imported

import com.storyglass.narration.core.OffsetMapper
import com.storyglass.narration.core.Segment
import com.storyglass.narration.core.WordRange

data class ImportedPlaybackSnapshot(
    val generation: Long,
    val canonicalOffset: Int,
    val highlight: WordRange?,
    val ready: Boolean,
    val playing: Boolean,
    val isTimingGap: Boolean = false,
    val confirmedCanonicalOffset: Int = canonicalOffset,
    val confirmedWordEnd: Int = highlight?.endExclusive ?: confirmedCanonicalOffset,
    val isApproximate: Boolean = false
)

/** Media3 can report READY before the timeline supplies a usable duration. */
internal fun pendingSeekMillis(chunk: ImportedChunk, offset: Int, duration: Long): Long? {
    if (duration <= 0 || chunk.text.isEmpty() || offset !in chunk.start..chunk.endExclusive) return null
    val fraction = (offset - chunk.start).toDouble() / chunk.text.length
    return (duration * fraction).toLong().coerceIn(0, duration)
}

class ConfirmedImportedProgress(initialOffset: Int) {
    private var generation = 0L
    private var confirmed = initialOffset.coerceAtLeast(0)
    private var highlight: WordRange? = null
    private val navigation = PausedCanonicalNavigation(initialOffset)

    fun navigate(target: Int): Long {
        generation++
        confirmed = target.coerceAtLeast(0)
        highlight = null
        navigation.navigate(confirmed)
        return generation
    }

    fun prepareExternalSeek() {
        navigation.clear()
    }

    /** Accepts the rounded player position without replacing an exact paused target. */
    fun acceptAudioDiscontinuity(canonicalOffset: Int, playing: Boolean): ImportedPlaybackSnapshot {
        val exactTarget = navigation.offsetWhilePaused(playing)
        generation++
        confirmed = (exactTarget ?: canonicalOffset).coerceAtLeast(0)
        highlight = null
        return snapshot()
    }

    fun observe(chunk: ImportedChunk, positionMs: Long, durationMs: Long, ready: Boolean, playing: Boolean): ImportedPlaybackSnapshot {
        if (ready && durationMs > 0) {
            val segment = Segment(chunk.text, chunk.start)
            confirmed = OffsetMapper.canonicalOffset(segment, positionMs, durationMs)
            highlight = OffsetMapper.estimatedWord(segment, positionMs, durationMs)
        }
        navigation.offsetWhilePaused(playing)?.let { target ->
            confirmed = target
            highlight = null
        }
        return ImportedPlaybackSnapshot(generation, confirmed, highlight, ready, playing)
    }

    fun snapshot(ready: Boolean = false, playing: Boolean = false) = ImportedPlaybackSnapshot(generation, confirmed, highlight, ready, playing)
}

/** Audio cues may round a seek; a paused reader retains the requested text position. */
class PausedCanonicalNavigation(initialOffset: Int? = null) {
    private var target: Int? = initialOffset

    fun navigate(offset: Int) { target = offset }

    fun clear() { target = null }

    fun offsetWhilePaused(playing: Boolean): Int? {
        if (playing) target = null
        return target
    }
}

data class RewindTarget(val chunkIndex: Int, val positionMs: Long)

object CrossChunkRewind {
    const val TARGET_MS = 10_000L
    const val UNKNOWN_DURATION_FALLBACK_MS = 10_000L

    fun target(currentChunk: Int, currentPositionMs: Long, knownDurationsMs: Map<Int, Long>): RewindTarget {
        return CrossChunkSeek.target(
            currentChunk, currentPositionMs, -TARGET_MS, currentChunk + 1, knownDurationsMs
        )
    }
}

object CrossChunkSeek {
    fun target(
        currentChunk: Int,
        currentPositionMs: Long,
        deltaMs: Long,
        chunkCount: Int,
        knownDurationsMs: Map<Int, Long>,
        unknownDurationMs: (Int) -> Long = { CrossChunkRewind.UNKNOWN_DURATION_FALLBACK_MS }
    ): RewindTarget {
        require(currentChunk in 0 until chunkCount && deltaMs != 0L)
        fun duration(index: Int): Long = knownDurationsMs[index]?.takeIf { it > 0 }
            ?: unknownDurationMs(index).coerceAtLeast(1L)
        if (deltaMs > 0) {
            var remaining = deltaMs
            var index = currentChunk
            var position = currentPositionMs.coerceIn(0, duration(index))
            while (true) {
                val available = duration(index) - position
                if (remaining <= available) return RewindTarget(index, position + remaining)
                remaining -= available
                if (index + 1 >= chunkCount) return RewindTarget(index, duration(index))
                index++
                position = 0
            }
        }
        var remaining = -deltaMs
        var index = currentChunk
        var position = currentPositionMs.coerceAtLeast(0)
        if (position >= remaining) return RewindTarget(index, position - remaining)
        remaining -= position
        index--
        while (index >= 0) {
            val priorDuration = duration(index)
            if (priorDuration >= remaining) return RewindTarget(index, priorDuration - remaining)
            remaining -= priorDuration
            index--
        }
        return RewindTarget(0, 0)
    }
}
