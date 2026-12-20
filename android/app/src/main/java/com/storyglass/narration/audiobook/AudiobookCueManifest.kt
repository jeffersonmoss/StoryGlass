package com.storyglass.narration.audiobook

data class AudiobookTrack(
    val trackId: String,
    val relativePath: String,
    val mediaType: String,
    val sha256: String,
    val byteLength: Long,
    val durationMs: Long,
    val canonicalStart: Int,
    val canonicalEndExclusive: Int
) {
    init {
        require(AudiobookCueContract.TRACK_ID.matches(trackId))
        require(AudiobookCueContract.safeRelativeAudioPath(relativePath))
        require(AudiobookCueContract.MEDIA_TYPE.matches(mediaType))
        require(AudiobookCueContract.SHA256.matches(sha256))
        require(byteLength in 1..AudiobookCueContract.MAX_TRACK_BYTES)
        require(durationMs in 1..AudiobookCueContract.MAX_TRACK_DURATION_MS)
        require(canonicalStart >= 0 && canonicalEndExclusive > canonicalStart)
    }
}

data class AudiobookCue(
    val trackId: String,
    val startMs: Long,
    val endMs: Long,
    val canonicalStart: Int,
    val canonicalEndExclusive: Int,
    val chapterId: String,
    val sentenceId: String,
    val source: String,
    /** Legacy confidence for v1; raw acoustic score for v2. Inspect [scoreSemantics] before use. */
    val confidencePermille: Int
) {
    val chapterStart: Int = chapterId.substringAfter('@').toInt()
    val sentenceStart: Int
    val sentenceEndExclusive: Int
    val scoreSemantics: AudiobookCueScoreSemantics get() = when (source) {
        AudiobookCueContract.SOURCE_GENERATED -> AudiobookCueScoreSemantics.EXACT_GENERATED
        AudiobookCueContract.SOURCE_ALIGNED -> AudiobookCueScoreSemantics.LEGACY_ALIGNMENT_CONFIDENCE
        else -> AudiobookCueScoreSemantics.RAW_CTC_TOKEN_EMISSION_MEAN
    }

    val acousticScorePermille: Int? get() =
        confidencePermille.takeIf { source == AudiobookCueContract.SOURCE_ASR_CTC_WORD }

    init {
        require(AudiobookCueContract.TRACK_ID.matches(trackId))
        require(startMs >= 0 && endMs > startMs)
        require(canonicalStart >= 0 && canonicalEndExclusive > canonicalStart)
        require(AudiobookCueContract.CHAPTER_ID.matches(chapterId))
        require(chapterStart <= canonicalStart)
        val sentenceRange = requireNotNull(AudiobookCueContract.sentenceRange(sentenceId))
        sentenceStart = sentenceRange.first
        sentenceEndExclusive = sentenceRange.second
        require(sentenceRange.first <= canonicalStart && sentenceRange.second >= canonicalEndExclusive)
        require(source in AudiobookCueContract.CUE_SOURCES)
        require(confidencePermille in 0..1_000)
        require(source != AudiobookCueContract.SOURCE_GENERATED || confidencePermille == 1_000)
        require(source != AudiobookCueContract.SOURCE_ALIGNED ||
            confidencePermille >= AudiobookCueContract.MIN_ALIGNMENT_CONFIDENCE_PERMILLE)
        require(source != AudiobookCueContract.SOURCE_ASR_CTC_WORD ||
            confidencePermille >= AudiobookCueContract.MIN_CTC_ACOUSTIC_SCORE_PERMILLE)
    }
}

data class AudiobookTimingGap(
    val trackId: String,
    val startMs: Long,
    val endMs: Long,
    val canonicalStart: Int,
    val canonicalEndExclusive: Int
)

/** Exact request-level PCM bounds. Positions *inside* these spans remain estimates. */
data class AudiobookGenerationSpan(
    val trackId: String,
    val startFrame: Long,
    val endFrameExclusive: Long,
    val canonicalStart: Int,
    val canonicalEndExclusive: Int
)

class AudiobookGenerationTiming(
    val sourceSha256: String,
    val bindingSha256: String,
    val handoffSha256: String,
    val sampleRate: Int,
    spans: List<AudiobookGenerationSpan>
) {
    val spans = spans.toList()
    init {
        require(listOf(sourceSha256, bindingSha256, handoffSha256).all(AudiobookCueContract.SHA256::matches))
        require(sampleRate in 8_000..192_000)
        require(this.spans.size in 1..AudiobookCueContract.MAX_GENERATION_SPANS)
    }
}

enum class AudiobookCueScoreSemantics {
    EXACT_GENERATED,
    LEGACY_ALIGNMENT_CONFIDENCE,
    /** Raw MMS_FA token-emission mean score; not a calibrated correctness probability. */
    RAW_CTC_TOKEN_EMISSION_MEAN
}

class AudiobookCueManifest(
    val editionId: String,
    val canonicalSha256: String,
    val canonicalLength: Int,
    tracks: List<AudiobookTrack>,
    cues: List<AudiobookCue>,
    val schemaVersion: String = AudiobookCueContract.SCHEMA,
    timingGaps: List<AudiobookTimingGap> = emptyList(),
    val generationTiming: AudiobookGenerationTiming? = null
) {
    val tracks: List<AudiobookTrack> = tracks.toList()
    val cues: List<AudiobookCue> = cues.toList()
    val timingGaps: List<AudiobookTimingGap> = timingGaps.toList()
    /** Kept in the encoded index, excluded from all reader and confirmation paths. */
    internal val suppressedCues: Set<AudiobookCue>
    val totalDurationMs: Long = this.tracks.sumOf(AudiobookTrack::durationMs)
    val totalAudioBytes: Long = this.tracks.sumOf(AudiobookTrack::byteLength)

    init {
        require(AudiobookCueContract.SHA256.matches(editionId))
        require(AudiobookCueContract.SHA256.matches(canonicalSha256))
        require(AudiobookCueContract.isSupportedSchema(schemaVersion))
        require(canonicalLength > 0)
        require(this.tracks.size in 1..AudiobookCueContract.MAX_TRACKS)
        require(this.cues.size in 1..AudiobookCueContract.maxCuesFor(schemaVersion))
        require(this.cues.all { cue -> when (schemaVersion) {
            AudiobookCueContract.SCHEMA_V1 -> cue.source in AudiobookCueContract.V1_CUE_SOURCES
            AudiobookCueContract.SCHEMA_V2, AudiobookCueContract.SCHEMA_V3 -> cue.source == AudiobookCueContract.SOURCE_ASR_CTC_WORD
            else -> false
        } })
        require(AudiobookCueContract.hasWordCues(schemaVersion) || this.timingGaps.isEmpty())
        require((schemaVersion == AudiobookCueContract.SCHEMA_V3) == (generationTiming != null))
        require(this.tracks.map(AudiobookTrack::trackId).distinct().size == this.tracks.size)
        require(this.tracks.map(AudiobookTrack::relativePath).distinct().size == this.tracks.size)
        require(this.tracks.all { it.canonicalEndExclusive <= canonicalLength })
        require(this.tracks.zipWithNext().all { (first, second) ->
            first.canonicalEndExclusive <= second.canonicalStart
        })
        require(totalDurationMs in 1..AudiobookCueContract.MAX_TOTAL_DURATION_MS)
        require(totalAudioBytes in 1..AudiobookCueContract.MAX_TOTAL_AUDIO_BYTES)

        val trackOrder = this.tracks.mapIndexed { index, track -> track.trackId to index }.toMap()
        val tracksById = this.tracks.associateBy(AudiobookTrack::trackId)
        generationTiming?.let { timing ->
            var previous: AudiobookGenerationSpan? = null
            timing.spans.forEach { span ->
                val track = requireNotNull(tracksById[span.trackId])
                require(span.startFrame >= 0 && span.endFrameExclusive > span.startFrame)
                require(span.endFrameExclusive <= (track.durationMs + 1) * timing.sampleRate / 1_000)
                require((span.endFrameExclusive - span.startFrame) * 1_000 <=
                    AudiobookCueContract.MAX_GENERATION_SPAN_MS * timing.sampleRate)
                require(span.canonicalStart >= track.canonicalStart &&
                    span.canonicalEndExclusive > span.canonicalStart &&
                    span.canonicalEndExclusive <= track.canonicalEndExclusive)
                previous?.let { prior ->
                    require(trackOrder.getValue(prior.trackId) <= trackOrder.getValue(span.trackId))
                    require(prior.canonicalEndExclusive <= span.canonicalStart)
                    require(prior.trackId != span.trackId || prior.endFrameExclusive <= span.startFrame)
                }
                previous = span
            }
        }
        require(this.timingGaps.all { gap ->
            val track = tracksById[gap.trackId] ?: return@all false
            gap.startMs >= 0 && gap.endMs > gap.startMs && gap.endMs <= track.durationMs &&
                gap.canonicalStart >= track.canonicalStart &&
                gap.canonicalEndExclusive >= gap.canonicalStart &&
                gap.canonicalEndExclusive <= track.canonicalEndExclusive
        })
        require(this.timingGaps.all { gap -> this.cues.none { cue ->
            cue.trackId == gap.trackId &&
                cue.startMs < gap.endMs && gap.startMs < cue.endMs ||
                cue.trackId == gap.trackId &&
                cue.canonicalStart < gap.canonicalEndExclusive && gap.canonicalStart < cue.canonicalEndExclusive
        } })
        require(this.timingGaps.groupBy(AudiobookTimingGap::trackId).values.all { gaps ->
            gaps.sortedBy(AudiobookTimingGap::startMs).zipWithNext().all { (a, b) ->
                a.endMs <= b.startMs && a.canonicalEndExclusive <= b.canonicalStart
            }
        })
        require(this.timingGaps.all { gap ->
            val track = tracksById.getValue(gap.trackId)
            val cues = this.cues.filter { it.trackId == gap.trackId }.sortedBy(AudiobookCue::startMs)
            val before = cues.lastOrNull { it.endMs <= gap.startMs }
            val after = cues.firstOrNull { it.startMs >= gap.endMs }
            (gap.startMs == 0L || before?.endMs == gap.startMs) &&
                (gap.endMs == track.durationMs || after?.startMs == gap.endMs) &&
                (gap.canonicalStart == track.canonicalStart || before?.canonicalEndExclusive == gap.canonicalStart) &&
                (gap.canonicalEndExclusive == track.canonicalEndExclusive || after?.canonicalStart == gap.canonicalEndExclusive)
        })
        val cueTrackIds = HashSet<String>(this.tracks.size)
        var previousCue: AudiobookCue? = null
        require(this.cues.all { cue ->
            val track = tracksById[cue.trackId] ?: return@all false
            cueTrackIds += cue.trackId
            val previous = previousCue
            val ordered = previous == null || run {
                val firstTrack = requireNotNull(trackOrder[previous.trackId])
                val secondTrack = requireNotNull(trackOrder[cue.trackId])
                when {
                    firstTrack > secondTrack -> false
                    firstTrack < secondTrack -> previous.canonicalEndExclusive <= cue.canonicalStart
                    else -> previous.endMs <= cue.startMs &&
                        previous.canonicalEndExclusive <= cue.canonicalStart
                }
            }
            previousCue = cue
            ordered && cue.endMs <= track.durationMs &&
                cue.canonicalStart >= track.canonicalStart &&
                cue.canonicalEndExclusive <= track.canonicalEndExclusive &&
                cue.sentenceEndExclusive <= canonicalLength
        })
        require(cueTrackIds.size == this.tracks.size)
        suppressedCues = if (generationTiming == null) emptySet() else buildSet {
            val rate = generationTiming.sampleRate
            val spans = generationTiming.spans.groupBy(AudiobookGenerationSpan::trackId)
            this@AudiobookCueManifest.cues.groupBy(AudiobookCue::trackId).forEach { (trackId, cues) ->
                val values = spans[trackId].orEmpty()
                var index = 0
                var owner = 0
                var usable = false
                cues.forEach { cue ->
                    val start = cue.startMs * rate
                    val end = cue.endMs * rate
                    while (index < values.size && values[index].endFrameExclusive * 1_000 <= start) index++
                    var conflict = index > 0 && cue.canonicalStart < values[index - 1].canonicalEndExclusive
                    var overlapping = index
                    while (overlapping < values.size && values[overlapping].startFrame * 1_000 < end) {
                        val span = values[overlapping++]
                        conflict = conflict || cue.canonicalStart < span.canonicalStart ||
                            cue.canonicalEndExclusive > span.canonicalEndExclusive
                    }
                    if (overlapping < values.size && cue.canonicalEndExclusive > values[overlapping].canonicalStart) {
                        conflict = true
                    }
                    if (conflict) {
                        while (owner < values.size && values[owner].canonicalEndExclusive <= cue.canonicalStart) owner++
                        val span = requireNotNull(values.getOrNull(owner))
                        require(cue.canonicalStart >= span.canonicalStart &&
                            cue.canonicalEndExclusive <= span.canonicalEndExclusive)
                        val spill = maxOf(span.startFrame * 1_000 - start, end - span.endFrameExclusive * 1_000)
                        require(spill <= AudiobookCueContract.MAX_CUE_SPILL_MS * rate)
                        add(cue)
                    } else {
                        usable = true
                    }
                }
                require(usable) { "Every track requires usable measured navigation cues" }
            }
        }
    }
}

object AudiobookCueContract {
    const val SCHEMA_V1 = "storyglass-audiobook-cues-v1"
    const val SCHEMA_V2 = "storyglass-audiobook-words-v2"
    const val SCHEMA_V3 = "storyglass-audiobook-bounded-v3"
    const val GENERATION_TIMING_SCHEMA = "storyglass-generator-timing-v1"
    const val MAX_GENERATION_SPANS = 100_000
    const val MAX_GENERATION_SPAN_MS = 300_000L
    const val MAX_CUE_SPILL_MS = 2_000L
    /** Legacy alias retained for existing callers and v1 package creation. */
    const val SCHEMA = SCHEMA_V1
    const val MAX_MANIFEST_BYTES = 64 * 1024 * 1024
    const val MAX_TRACKS = 2_000
    const val MAX_CUES_V1 = 250_000
    const val MAX_CUES_V2 = 500_000
    /** Legacy alias retained for existing validation and tests. */
    const val MAX_CUES = MAX_CUES_V1
    const val MAX_TRACK_BYTES = 4L * 1024 * 1024 * 1024
    const val MAX_TOTAL_AUDIO_BYTES = 64L * 1024 * 1024 * 1024
    const val MAX_TRACK_DURATION_MS = 14L * 24 * 60 * 60 * 1_000
    const val MAX_TOTAL_DURATION_MS = 30L * 24 * 60 * 60 * 1_000
    val SHA256 = Regex("[0-9a-f]{64}")
    val TRACK_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    val MEDIA_TYPE = Regex("audio/[a-z0-9][a-z0-9.+-]{0,63}")
    val CHAPTER_ID = Regex("chapter@[0-9]{1,10}")
    private val SENTENCE_ID = Regex("sentence@([0-9]{1,10}):([0-9]{1,10})")
    const val SOURCE_GENERATED = "GENERATED_CANONICAL"
    const val SOURCE_ALIGNED = "OFFLINE_ALIGNED"
    const val SOURCE_ASR_CTC_WORD = "ASR_CTC_WORD"
    const val MIN_ALIGNMENT_CONFIDENCE_PERMILLE = 950
    const val MIN_CTC_ACOUSTIC_SCORE_PERMILLE = 250
    val V1_CUE_SOURCES = setOf(SOURCE_GENERATED, SOURCE_ALIGNED)
    val CUE_SOURCES = V1_CUE_SOURCES + SOURCE_ASR_CTC_WORD
    val SUPPORTED_SCHEMAS = setOf(SCHEMA_V1, SCHEMA_V2, SCHEMA_V3)

    fun hasWordCues(schema: String): Boolean = schema == SCHEMA_V2 || schema == SCHEMA_V3

    fun isSupportedSchema(value: String): Boolean = value in SUPPORTED_SCHEMAS

    fun maxCuesFor(schema: String): Int = when (schema) {
        SCHEMA_V1 -> MAX_CUES_V1
        SCHEMA_V2, SCHEMA_V3 -> MAX_CUES_V2
        else -> 0
    }

    fun sentenceRange(value: String): Pair<Int, Int>? = SENTENCE_ID.matchEntire(value)?.let { match ->
        val start = match.groupValues[1].toIntOrNull() ?: return null
        val end = match.groupValues[2].toIntOrNull() ?: return null
        if (end > start) start to end else null
    }

    fun safeRelativeAudioPath(value: String): Boolean {
        if (value.length !in 7..240 || !value.startsWith("audio/") || '\\' in value) return false
        return value.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }
}
