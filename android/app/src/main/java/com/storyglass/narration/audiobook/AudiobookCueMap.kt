package com.storyglass.narration.audiobook

import com.storyglass.narration.core.OffsetMapper
import com.storyglass.narration.core.Segment
import com.storyglass.narration.core.WordRange
import com.storyglass.narration.playback.HeadsetSkipPolicy
import com.storyglass.narration.playback.imported.CrossChunkSeek
import com.storyglass.narration.playback.imported.RewindTarget

data class AudiobookCanonicalPosition(
    val canonicalOffset: Int,
    val highlight: WordRange?,
    /** True only when neither a measured cue nor a bounded interpolation can place audio. */
    val isTimingGap: Boolean = false,
    /** Persisted and provider-safe boundary; never advances through an estimate. */
    val confirmedCanonicalOffset: Int = canonicalOffset,
    val confirmedWordEnd: Int = highlight?.endExclusive ?: confirmedCanonicalOffset,
    val isApproximate: Boolean = false
)

class AudiobookCueMap(
    private val manifest: AudiobookCueManifest,
    private val canonicalText: String
) {
    init {
        require(canonicalText.length == manifest.canonicalLength)
        manifest.generationTiming?.spans?.forEach { span ->
            require(span.canonicalStart == 0 || !Character.isLowSurrogate(canonicalText[span.canonicalStart]))
            require(span.canonicalEndExclusive == canonicalText.length ||
                !Character.isLowSurrogate(canonicalText[span.canonicalEndExclusive]))
        }
    }
    private data class IndexedCue(val cue: AudiobookCue, val words: Array<WordRange>?)

    private val trackOrder = manifest.tracks.mapIndexed { index, track -> track.trackId to index }.toMap()
    private val indexedCues = manifest.cues.mapNotNull { cue ->
        if (cue in manifest.suppressedCues) return@mapNotNull null
        IndexedCue(
            cue,
            if (AudiobookCueContract.hasWordCues(manifest.schemaVersion)) null else {
                OffsetMapper.words(Segment(
                    canonicalText.substring(cue.canonicalStart, cue.canonicalEndExclusive),
                    cue.canonicalStart
                )).toTypedArray()
            }
        )
    }
    private val cuesByTrack = indexedCues.groupBy { it.cue.trackId }
    private val timingGapsByTrack = manifest.timingGaps.groupBy { it.trackId }
    private val trackDurations = manifest.tracks.mapIndexed { index, track -> index to track.durationMs }.toMap()
    private data class InterpolatedGap(
        val prior: AudiobookCue,
        val trackIndex: Int,
        val nextStartMs: Long,
        val nextCanonicalStart: Int,
        val words: Array<WordRange>
    ) {
        fun at(positionMs: Long): AudiobookCanonicalPosition {
            val duration = (nextStartMs - prior.endMs).coerceAtLeast(1L)
            val fraction = (positionMs - prior.endMs).coerceIn(0L, duration).toDouble() / duration
            val word = words[(fraction * words.size).toInt().coerceAtMost(words.lastIndex)]
            return AudiobookCanonicalPosition(
                word.start, word, confirmedCanonicalOffset = prior.canonicalEndExclusive,
                confirmedWordEnd = prior.canonicalEndExclusive, isApproximate = true
            )
        }

        fun locationFor(offset: Int, bounded: Boolean): RewindTarget? {
            if (offset < prior.canonicalEndExclusive ||
                (!bounded && offset == prior.canonicalEndExclusive)) return null
            val index = words.indexOfFirst { offset < it.endExclusive }
            val duration = (nextStartMs - prior.endMs).coerceAtLeast(1L)
            if (index >= 0) {
                val rounding = if (bounded) words.lastIndex else 0
                val position = prior.endMs + (duration * index + rounding) / words.size
                return RewindTarget(trackIndex, position.coerceAtMost(nextStartMs - 1))
            }
            return if (offset < nextCanonicalStart) RewindTarget(trackIndex, nextStartMs) else null
        }
    }

    private val confirmedBeforeTrack = IntArray(manifest.tracks.size).also { confirmed ->
        var lastConfirmed = 0
        manifest.tracks.forEachIndexed { index, track ->
            confirmed[index] = lastConfirmed
            cuesByTrack[track.trackId]?.lastOrNull()?.let { lastConfirmed = it.cue.canonicalEndExclusive }
        }
    }
    private data class GenerationChunk(
        val span: AudiobookGenerationSpan,
        val startMs: Long,
        val endMs: Long,
        val words: List<WordRange>
    )
    private val generationByTrack = manifest.generationTiming?.let { timing ->
        timing.spans.map { span ->
            GenerationChunk(span,
                (span.startFrame * 1_000 + timing.sampleRate - 1) / timing.sampleRate,
                (span.endFrameExclusive * 1_000 + timing.sampleRate - 1) / timing.sampleRate,
                OffsetMapper.words(Segment(canonicalText.substring(span.canonicalStart,
                    span.canonicalEndExclusive), span.canonicalStart)))
        }.groupBy { it.span.trackId }
    }.orEmpty()
    private val allGenerationChunks = generationByTrack.values.flatten()

    private val interpolatedGapsByPrior: Map<AudiobookCue, InterpolatedGap> = buildMap {
        if (!AudiobookCueContract.hasWordCues(manifest.schemaVersion)) return@buildMap
        cuesByTrack.forEach { (trackId, cues) ->
            val firstChunk = generationByTrack[trackId]?.firstOrNull()
            if (manifest.generationTiming != null && firstChunk == null) return@forEach
            for (index in cues.indices) {
                val prior = cues[index].cue
                if (firstChunk != null && (prior.endMs >= firstChunk.startMs ||
                        prior.canonicalEndExclusive >= firstChunk.span.canonicalStart)) break
                val next = cues.getOrNull(index + 1)?.cue?.takeIf {
                    firstChunk == null || (it.startMs <= firstChunk.startMs &&
                        it.canonicalStart <= firstChunk.span.canonicalStart)
                }
                val endMs = next?.startMs ?: firstChunk?.startMs ?: break
                val end = next?.canonicalStart ?: requireNotNull(firstChunk).span.canonicalStart
                val start = prior.canonicalEndExclusive
                if (endMs <= prior.endMs || isIgnorableGap(start, end)) continue
                if (firstChunk != null && timingGapsByTrack[trackId].orEmpty().any {
                        prior.endMs < it.endMs && it.startMs < endMs ||
                            start < it.canonicalEndExclusive && it.canonicalStart < end
                    }) continue
                val words = OffsetMapper.words(Segment(canonicalText.substring(start, end), start)).toTypedArray()
                if (words.isNotEmpty()) put(prior, InterpolatedGap(prior, trackOrder.getValue(trackId), endMs, end, words))
            }
        }
    }

    fun canonicalAt(trackIndex: Int, positionMs: Long): AudiobookCanonicalPosition? {
        val track = manifest.tracks.getOrNull(trackIndex) ?: return null
        val position = positionMs.coerceIn(0, track.durationMs)
        val cues = cuesByTrack[track.trackId].orEmpty()
        if (cues.isEmpty()) {
            val confirmed = confirmedBeforeTrack[trackIndex]
            return AudiobookCanonicalPosition(
                confirmed,
                null,
                !isIgnorableGap(confirmed, track.canonicalEndExclusive)
            )
        }
        val cue = cueAtTime(cues, position)
            ?: cues.lastOrNull()?.takeIf { position == track.durationMs && position == it.cue.endMs }
        if (cue != null) return mappedPosition(cue, position)
        val insertion = firstCueStartingAfter(cues, position)
        val prior = cues.getOrNull(insertion - 1)?.cue
        val next = cues.getOrNull(insertion)?.cue
        val confirmed = prior?.canonicalEndExclusive ?: confirmedBeforeTrack[trackIndex]
        // A v3 request with exact canonical/PCM binding can place presentation inside
        // an ASR measurement gap, but never advances the measured confirmation boundary.
        if (manifest.generationTiming != null) {
            generationAt(track.trackId, position)?.let { chunk ->
                return approximateWithin(chunk, position, prior, next, confirmed)
            }
        }
        timingGapsByTrack[track.trackId].orEmpty().firstOrNull { position in it.startMs until it.endMs }?.let { gap ->
            val boundary = if (manifest.generationTiming == null) gap.canonicalStart
                else minOf(gap.canonicalStart, confirmed)
            return AudiobookCanonicalPosition(boundary, null, true, boundary, boundary)
        }
        prior?.let(interpolatedGapsByPrior::get)?.takeIf { position >= it.prior.endMs && position < it.nextStartMs }
            ?.let { return it.at(position) }
        if (manifest.generationTiming != null) {
            // Hold presentation at the preceding request end through inserted silence;
            // never snap it back to a distant measured cue or invent a spoken word.
            val preceding = generationAtOrBefore(track.trackId, position)
            val following = generationByTrack[track.trackId].orEmpty().getOrNull(
                generationInsertion(track.trackId, position))
            val canHold = preceding != null && isIgnorableGap(preceding.span.canonicalEndExclusive,
                following?.span?.canonicalStart ?: track.canonicalEndExclusive)
            val held = if (canHold) maxOf(confirmed, preceding!!.span.canonicalEndExclusive) else confirmed
            return AudiobookCanonicalPosition(held, null,
                !canHold && !isIgnorableGap(confirmed, next?.canonicalStart ?: track.canonicalEndExclusive),
                confirmed, confirmed, canHold)
        }
        val gapEnd = next?.canonicalStart ?: track.canonicalEndExclusive
        return AudiobookCanonicalPosition(
            confirmed,
            null,
            !isIgnorableGap(confirmed, gapEnd)
        )
    }

    fun locationForCanonical(canonicalOffset: Int): RewindTarget? {
        val offset = canonicalOffset.coerceIn(0, manifest.canonicalLength)
        val insertion = firstCueStartingAfterCanonical(offset)
        val prior = indexedCues.getOrNull(insertion - 1)
        prior?.takeIf { offset < it.cue.canonicalEndExclusive }?.let {
            return locationWithin(it.cue, offset)
        }
        val inMeasuredGap = manifest.timingGaps.any {
            offset >= it.canonicalStart && offset < it.canonicalEndExclusive
        }
        if (manifest.generationTiming != null) {
            val next = indexedCues.getOrNull(insertion)?.cue
            val chunks = allGenerationChunks
            var low = 0; var high = chunks.size
            while (low < high) {
                val mid = (low + high).ushr(1)
                if (chunks[mid].span.canonicalEndExclusive <= offset) low = mid + 1 else high = mid
            }
            val chunk = chunks.getOrNull(low)
            if (chunk != null && offset >= chunk.span.canonicalStart) {
                val bounds = localBounds(chunk, prior?.cue, next)
                val width = (bounds.canonicalEnd - bounds.canonicalStart).coerceAtLeast(1)
                val elapsed = (offset - bounds.canonicalStart).coerceIn(0, width).toLong() *
                    (bounds.endMs - bounds.startMs)
                return RewindTarget(trackOrder.getValue(chunk.span.trackId),
                    bounds.startMs + (elapsed + width - 1) / width)
            }
            // Never use an inferred seam or neighboring cue to fill an explicit gap.
            // Only a bound generation span above can resolve it.
            if (inMeasuredGap) return null
            val preceding = chunks.getOrNull(low - 1)
            val gapStart = preceding?.span?.canonicalEndExclusive ?: 0
            if (chunk != null && offset >= gapStart && isIgnorableGap(gapStart, chunk.span.canonicalStart)) {
                return RewindTarget(trackOrder.getValue(chunk.span.trackId), chunk.startMs)
            }
            if (chunk == null && preceding != null && isIgnorableGap(gapStart, manifest.canonicalLength)) {
                val index = trackOrder.getValue(preceding.span.trackId)
                return RewindTarget(index, preceding.endMs.coerceAtMost(manifest.tracks[index].durationMs))
            }
        }
        if (inMeasuredGap) return null
        prior?.cue?.let(interpolatedGapsByPrior::get)
            ?.locationFor(offset, bounded = manifest.generationTiming != null)?.let { return it }
        val next = indexedCues.getOrNull(insertion)
        val gapStart = prior?.cue?.canonicalEndExclusive ?: 0
        val gapEnd = next?.cue?.canonicalStart ?: manifest.canonicalLength
        if (!isIgnorableGap(gapStart, gapEnd)) return null
        return when {
            next != null -> locationWithin(next.cue, next.cue.canonicalStart)
            prior != null -> locationWithin(prior.cue, prior.cue.canonicalEndExclusive)
            else -> null
        }
    }

    /** Activation may start fresh at zero or restart before the first measured cue. */
    fun resumeLocationForCanonical(canonicalOffset: Int): RewindTarget? {
        val offset = canonicalOffset.coerceIn(0, manifest.canonicalLength)
        val first = indexedCues.firstOrNull()?.cue
        if (offset <= 0) {
            return manifest.tracks.firstOrNull()?.let { RewindTarget(0, 0) }
        }
        if (first == null) return locationForCanonical(offset)
        if (offset < first.canonicalStart) {
            if (manifest.generationTiming != null) locationForCanonical(offset)?.let { return it }
            return manifest.tracks.firstOrNull()?.let { RewindTarget(0, 0) }
        }
        if (offset == first.canonicalStart) {
            return locationWithin(first, first.canonicalStart)
        }
        val insertion = firstCueStartingAfterCanonical(offset)
        val prior = indexedCues.getOrNull(insertion - 1)?.cue
        prior?.takeIf { it.canonicalEndExclusive == offset }
            ?.let { locationWithin(it, it.canonicalStart) }
            ?.let { return it }
        return locationForCanonical(offset)
    }

    private val trackStarts = manifest.tracks.runningFold(0L) { total, track -> total + track.durationMs }

    /** A hole or a badly displaced anchor must never reverse the controls or jump minutes away. */
    internal fun skipTarget(
        trackIndex: Int, positionMs: Long, step: HeadsetSkipPolicy, targetOffset: Int?
    ): RewindTarget {
        val origin = RewindTarget(trackIndex, positionMs)
        val proposed = directSkip(origin, step, targetOffset)
        if (step != HeadsetSkipPolicy.BACK) return proposed

        // A time fallback in just one direction can make Next pass the original word.
        // Preview it on the timeline. Nothing touches the player until we pick one target.
        val forward = HeadsetSkipPolicy.FORWARD
        val departure = elapsed(origin)
        // A few milliseconds of overlap can still be the same word. Keep at least
        // one ordinary word's worth of audio when the recording has room.
        val oneWordMs = forward.fallbackMs / forward.words
        if (elapsed(proposed) == 0L || departure - elapsed(proposed) >= forward.maximumMs + oneWordMs) return proposed
        fun preview(from: RewindTarget): Long {
            val position = canonicalAt(from.chunkIndex, from.positionMs)
            val next = position?.takeUnless { it.isTimingGap }?.let {
                forward.target(canonicalText, it.canonicalOffset)
            }
            return elapsed(directSkip(from, forward, next))
        }
        val returned = preview(proposed)
        if (returned <= departure - oneWordMs) return proposed

        // Allow the normal overlap. If this lands in yet another timing regime, the
        // longest allowed forward jump gives a hard bound without a search loop.
        val overlap = -step.fallbackMs - forward.fallbackMs
        val adjusted = seekBy(trackIndex, positionMs, -(returned - elapsed(proposed) + overlap))
        if (elapsed(adjusted) == 0L || preview(adjusted) <= departure - overlap) return adjusted
        return seekBy(trackIndex, positionMs, -(forward.maximumMs + overlap))
    }

    private fun elapsed(target: RewindTarget) = trackStarts[target.chunkIndex] + target.positionMs

    private fun directSkip(origin: RewindTarget, step: HeadsetSkipPolicy, offset: Int?): RewindTarget {
        val mapped = offset?.let(::locationForCanonical)
        if (mapped != null && step.acceptsAudioDelta(elapsed(mapped) - elapsed(origin))) return mapped
        return seekBy(origin.chunkIndex, origin.positionMs, step.fallbackMs)
    }

    fun seekBy(trackIndex: Int, positionMs: Long, deltaMs: Long): RewindTarget =
        CrossChunkSeek.target(
            trackIndex, positionMs, deltaMs, manifest.tracks.size,
            trackDurations
        )

    private data class LocalBounds(val startMs: Long, val endMs: Long,
                                   val canonicalStart: Int, val canonicalEnd: Int)

    private fun localBounds(chunk: GenerationChunk, prior: AudiobookCue?, next: AudiobookCue?): LocalBounds {
        val span = chunk.span
        val left = prior?.takeIf { it.trackId == span.trackId && it.endMs >= chunk.startMs &&
            it.endMs < chunk.endMs && it.canonicalEndExclusive >= span.canonicalStart &&
            it.canonicalEndExclusive < span.canonicalEndExclusive }
        val right = next?.takeIf { it.trackId == span.trackId && it.startMs > chunk.startMs &&
            it.startMs <= chunk.endMs && it.canonicalStart > span.canonicalStart &&
            it.canonicalStart <= span.canonicalEndExclusive }
        return LocalBounds(left?.endMs ?: chunk.startMs, right?.startMs ?: chunk.endMs,
            left?.canonicalEndExclusive ?: span.canonicalStart,
            right?.canonicalStart ?: span.canonicalEndExclusive)
    }

    private fun generationInsertion(trackId: String, positionMs: Long): Int {
        val chunks = generationByTrack[trackId].orEmpty()
        var low = 0; var high = chunks.size
        while (low < high) {
            val mid = (low + high).ushr(1)
            if (chunks[mid].endMs <= positionMs) low = mid + 1 else high = mid
        }
        return low
    }

    private fun generationAt(trackId: String, positionMs: Long): GenerationChunk? =
        generationByTrack[trackId]?.getOrNull(generationInsertion(trackId, positionMs))
            ?.takeIf { positionMs >= it.startMs }

    private fun generationAtOrBefore(trackId: String, positionMs: Long): GenerationChunk? =
        generationByTrack[trackId]?.getOrNull(generationInsertion(trackId, positionMs) - 1)

    private fun approximateWithin(chunk: GenerationChunk, positionMs: Long, prior: AudiobookCue?,
                                  next: AudiobookCue?, confirmed: Int): AudiobookCanonicalPosition {
        val bounds = localBounds(chunk, prior, next)
        val duration = (bounds.endMs - bounds.startMs).coerceAtLeast(1)
        val elapsed = (positionMs - bounds.startMs).coerceIn(0, duration)
        val estimate = bounds.canonicalStart +
            (elapsed * (bounds.canonicalEnd - bounds.canonicalStart) / duration).toInt()
        val words = chunk.words
        var low = 0; var high = words.size
        while (low < high) {
            val mid = (low + high).ushr(1)
            if (words[mid].start <= estimate) low = mid + 1 else high = mid
        }
        val word = words.getOrNull((low - 1).coerceAtLeast(0))?.takeIf {
            it.start >= bounds.canonicalStart && it.endExclusive <= bounds.canonicalEnd
        }
        return AudiobookCanonicalPosition(word?.start ?: bounds.canonicalStart, word,
            confirmedCanonicalOffset = confirmed, confirmedWordEnd = confirmed, isApproximate = true)
    }

    private fun mappedPosition(indexed: IndexedCue, positionMs: Long): AudiobookCanonicalPosition {
        val cue = indexed.cue
        if (AudiobookCueContract.hasWordCues(manifest.schemaVersion)) {
            return if (positionMs >= cue.endMs) {
                AudiobookCanonicalPosition(cue.canonicalEndExclusive, null)
            } else {
                AudiobookCanonicalPosition(
                    cue.canonicalStart,
                    WordRange(cue.canonicalStart, cue.canonicalEndExclusive)
                )
            }
        }
        val duration = cue.endMs - cue.startMs
        val elapsed = (positionMs - cue.startMs).coerceIn(0, duration)
        val fraction = elapsed.toDouble() / duration
        val span = cue.canonicalEndExclusive - cue.canonicalStart
        val canonicalOffset = cue.canonicalStart + (span * fraction).toInt()
        val highlight = indexed.words?.takeIf { it.isNotEmpty() }?.let { words ->
            words[(fraction * words.size).toInt().coerceAtMost(words.lastIndex)]
        }
        return AudiobookCanonicalPosition(canonicalOffset, highlight)
    }

    private fun locationWithin(cue: AudiobookCue, offset: Int): RewindTarget? {
        val trackIndex = trackOrder[cue.trackId] ?: return null
        if (AudiobookCueContract.hasWordCues(manifest.schemaVersion)) {
            val position = if (offset >= cue.canonicalEndExclusive) cue.endMs else cue.startMs
            return RewindTarget(trackIndex, position)
        }
        val span = cue.canonicalEndExclusive - cue.canonicalStart
        val fraction = (offset - cue.canonicalStart).coerceIn(0, span).toDouble() / span
        val position = cue.startMs + ((cue.endMs - cue.startMs) * fraction).toLong()
        return RewindTarget(trackIndex, position.coerceIn(cue.startMs, cue.endMs))
    }

    private fun cueAtTime(cues: List<IndexedCue>, positionMs: Long): IndexedCue? {
        var low = 0
        var high = cues.lastIndex
        while (low <= high) {
            val middle = (low + high).ushr(1)
            val cue = cues[middle]
            when {
                positionMs < cue.cue.startMs -> high = middle - 1
                positionMs >= cue.cue.endMs -> low = middle + 1
                else -> return cue
            }
        }
        return null
    }

    private fun firstCueStartingAfter(cues: List<IndexedCue>, positionMs: Long): Int {
        var low = 0
        var high = cues.size
        while (low < high) {
            val middle = (low + high).ushr(1)
            if (cues[middle].cue.startMs <= positionMs) low = middle + 1 else high = middle
        }
        return low
    }

    private fun firstCueStartingAfterCanonical(offset: Int): Int {
        var low = 0
        var high = indexedCues.size
        while (low < high) {
            val middle = (low + high).ushr(1)
            if (indexedCues[middle].cue.canonicalStart <= offset) low = middle + 1 else high = middle
        }
        return low
    }

    private fun isIgnorableGap(start: Int, endExclusive: Int): Boolean {
        if (start !in 0..endExclusive || endExclusive > canonicalText.length) return false
        if (manifest.schemaVersion == AudiobookCueContract.SCHEMA_V1) {
            for (index in start until endExclusive) if (!canonicalText[index].isWhitespace()) return false
            return true
        }
        var index = start
        while (index < endExclusive) {
            val first = canonicalText[index]
            if (Character.isLowSurrogate(first)) return false
            if (Character.isHighSurrogate(first) &&
                (index + 1 >= endExclusive || !Character.isLowSurrogate(canonicalText[index + 1]))) return false
            val codePoint = Character.codePointAt(canonicalText, index)
            if (!Character.isWhitespace(codePoint) && !isPunctuation(codePoint)) return false
            index += Character.charCount(codePoint)
        }
        return true
    }

    private fun isPunctuation(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.CONNECTOR_PUNCTUATION.toInt(),
        Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt() -> true
        else -> false
    }
}
