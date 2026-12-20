package com.storyglass.narration.audiobook

import com.storyglass.narration.core.WordRange
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.playback.imported.RewindTarget
import com.storyglass.narration.playback.HeadsetSkipPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookCueMapTest {
    @Test fun previousAndNextUseRealWordTimesAcrossTracksAndLeaveAnOverlap() {
        val body = "word ".repeat(80)
        val tracks = (0..1).map { i ->
            AudiobookTrack("t$i", "audio/t$i.opus", "audio/ogg", "a".repeat(64),
                1234, 12_000, i * 200, (i + 1) * 200)
        }
        val cues = (0 until 80).map { i ->
            val at = (i % 40) * 300L
            AudiobookCue("t${i / 40}", at, at + 300, i * 5, i * 5 + 4, "chapter@0",
                "sentence@0:400", AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900)
        }
        val map = AudiobookCueMap(AudiobookCueManifest("a".repeat(64), Digests.sha256(body.toByteArray()),
            body.length, tracks, cues, AudiobookCueContract.SCHEMA_V2), body)
        fun skip(from: RewindTarget, step: HeadsetSkipPolicy): RewindTarget {
            val at = requireNotNull(map.canonicalAt(from.chunkIndex, from.positionMs)).canonicalOffset
            return map.skipTarget(from.chunkIndex, from.positionMs, step, step.target(body, at))
        }
        val start = RewindTarget(1, 3000) // Word 50 at 200 words per minute.
        val back = skip(start, HeadsetSkipPolicy.BACK)
        assertEquals(RewindTarget(0, 7500), back)
        val returned = skip(back, HeadsetSkipPolicy.FORWARD)
        assertEquals(RewindTarget(1, 1500), returned)
        assertTrue(requireNotNull(map.canonicalAt(returned.chunkIndex, returned.positionMs)).canonicalOffset <
            requireNotNull(map.canonicalAt(start.chunkIndex, start.positionMs)).canonicalOffset)
        // Vary the starting point across the seam. Both presses use actual clock positions.
        for (word in 25 until 80) {
            val origin = RewindTarget(word / 40, (word % 40) * 300L + 143L)
            val roundTrip = skip(skip(origin, HeadsetSkipPolicy.BACK), HeadsetSkipPolicy.FORWARD)
            val result = requireNotNull(map.canonicalAt(roundTrip.chunkIndex, roundTrip.positionMs))
            assertEquals((word - 5) * 5, result.canonicalOffset)
        }
        val backByTime = map.skipTarget(1, 3000, HeadsetSkipPolicy.BACK, null)
        assertEquals(RewindTarget(1, 1000), map.skipTarget(backByTime.chunkIndex,
            backByTime.positionMs, HeadsetSkipPolicy.FORWARD, null))
        assertEquals(RewindTarget(0, 0), skip(back, HeadsetSkipPolicy.BACK))
        assertEquals(RewindTarget(0, 5000), map.skipTarget(1, 3000, HeadsetSkipPolicy.BACK, null))
        assertEquals(RewindTarget(1, 11000), map.skipTarget(1, 3000, HeadsetSkipPolicy.FORWARD, 0))
    }

    @Test fun mixedTimingFallbackAndWordCuesCannotPassDeparture() {
        val text = "word ".repeat(100)
        // A slow stretch. At mid-word the 25-word jump exceeds the mapping bound, but
        // the next 20-word jump still fits. A blind 10-second rewind would overshoot.
        val track = AudiobookTrack("t", "audio/t.opus", "audio/ogg", "b".repeat(64),
            1234, 80_000, 0, text.length)
        val cues = (0 until 100).map { i ->
            AudiobookCue("t", i * 800L, (i + 1) * 800L, i * 5, i * 5 + 4, "chapter@0",
                "sentence@0:500", AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900)
        }
        val map = AudiobookCueMap(AudiobookCueManifest("a".repeat(64), Digests.sha256(text.toByteArray()),
            text.length, listOf(track), cues, AudiobookCueContract.SCHEMA_V2), text)
        fun at(ms: Long) = requireNotNull(map.canonicalAt(0, ms)).canonicalOffset
        fun step(ms: Long, direction: HeadsetSkipPolicy) =
            map.skipTarget(0, ms, direction, direction.target(text, at(ms))).positionMs
        for (departure in 20_001L..79_999L step 117L) {
            val back = step(departure, HeadsetSkipPolicy.BACK)
            val returned = step(back, HeadsetSkipPolicy.FORWARD)
            assertTrue(back < returned && returned < departure)
            assertTrue(at(returned) < at(departure))
            assertTrue(departure - back <= 20_000)
        }
        // Simulate a coarse anchor. Next would land just 150 ms earlier in the very same word.
        val coarse = map.skipTarget(0, 40_150, HeadsetSkipPolicy.BACK, 30 * 5)
        assertTrue(step(coarse.positionMs, HeadsetSkipPolicy.FORWARD) <= 38_150)
        // A standalone Next still gets all 20 words. No command history is involved.
        assertEquals(56_000L, step(40_000, HeadsetSkipPolicy.FORWARD))
        assertEquals(0L, step(400, HeadsetSkipPolicy.BACK))
    }

    @Test fun paragraphCuesKeepOverlapEvenWithVeryUnequalWordLengths() {
        val tokens = List(45) { "I" } + List(50) { "unambiguously" } + List(45) { "a" }
        val text = tokens.joinToString(" ")
        val starts = Regex("\\w+").findAll(text).map { it.range.first }.toList()
        val track = AudiobookTrack("story", "audio/story.opus", "audio/ogg", "b".repeat(64),
            1234, 36_000L, 0, text.length)
        val cue = AudiobookCue(track.trackId, 0, track.durationMs, 0, text.length, "chapter@0",
            "sentence@0:${text.length}", AudiobookCueContract.SOURCE_GENERATED, 1000)
        val map = AudiobookCueMap(AudiobookCueManifest("a".repeat(64), Digests.sha256(text.toByteArray()),
            text.length, listOf(track), listOf(cue)), text)
        fun fromTime(ms: Long) = requireNotNull(map.canonicalAt(0, ms)).canonicalOffset
        fun step(t: Long, direction: HeadsetSkipPolicy): Long =
            map.skipTarget(0, t, direction, direction.target(text, fromTime(t))).positionMs
        for (i in 25 until tokens.size) {
            val start = requireNotNull(map.locationForCanonical(starts[i])).positionMs
            val back = step(start, HeadsetSkipPolicy.BACK)
            val returned = step(back, HeadsetSkipPolicy.FORWARD)
            assertTrue("Return crossed departure at word $i", fromTime(returned) < fromTime(start))
            assertTrue(returned > back)
        }
    }

    @Test fun v2TerminalSuffixRemainsExplicitGapWithoutEstimatedCueOrSeek() {
        val body = "one two three"
        val partial = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(body.toByteArray()), body.length,
            listOf(AudiobookTrack("tail", "audio/tail.opus", "audio/ogg", "b".repeat(64),
                10, 40_000, 0, body.length)),
            listOf(AudiobookCue("tail", 0, 16_000, 0, 3, "chapter@0", "sentence@0:${body.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900)),
            AudiobookCueContract.SCHEMA_V2
        )
        val cueMap = AudiobookCueMap(partial, body)
        val result = requireNotNull(cueMap.canonicalAt(0, 30_000))
        assertEquals(true, result.isTimingGap)
        assertEquals(false, result.isApproximate)
        assertEquals(3, result.confirmedCanonicalOffset)
        assertNull(result.highlight)
        assertNull(cueMap.locationForCanonical(5))
    }

    @Test fun v2InternalTimingGapIsUnhighlightedAndUnseekable() {
        val value = "one two three four"
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("tail", "audio/tail.opus", "audio/ogg", "b".repeat(64),
                10, 3_000, 0, value.length)),
            listOf(
                AudiobookCue("tail", 0, 1_000, 0, 7, "chapter@0", "sentence@0:${value.length}",
                    AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900),
                AudiobookCue("tail", 2_000, 3_000, 14, value.length, "chapter@0", "sentence@0:${value.length}",
                    AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900)
            ), AudiobookCueContract.SCHEMA_V2,
            listOf(AudiobookTimingGap("tail", 1_000, 2_000, 7, 14))
        )
        val map = AudiobookCueMap(manifest, value)
        val gap = requireNotNull(map.canonicalAt(0, 1_500))
        assertTrue(gap.isTimingGap)
        assertFalse(gap.isApproximate)
        assertNull(gap.highlight)
        assertNull(map.locationForCanonical(9))
        assertNotNull(map.canonicalAt(0, 2_500)?.highlight)
        val ordinary = AudiobookCueManifest(manifest.editionId, manifest.canonicalSha256,
            manifest.canonicalLength, manifest.tracks, manifest.cues, manifest.schemaVersion)
        assertTrue(requireNotNull(AudiobookCueMap(ordinary, value).canonicalAt(0, 1_500)).isApproximate)
    }

    @Test fun explicitOpeningAndTerminalGapsNeverHighlightOrSeek() {
        val value = "one two three"
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("track", "audio/track.opus", "audio/ogg", "b".repeat(64),
                10, 3_000, 0, value.length)),
            listOf(AudiobookCue("track", 1_000, 2_000, 4, 7, "chapter@0", "sentence@0:${value.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900)), AudiobookCueContract.SCHEMA_V2,
            listOf(AudiobookTimingGap("track", 0, 1_000, 0, 4),
                AudiobookTimingGap("track", 2_000, 3_000, 7, value.length)))
        val map = AudiobookCueMap(manifest, value)
        listOf(500L, 2_500L).forEach { time ->
            val gap = requireNotNull(map.canonicalAt(0, time))
            assertTrue(gap.isTimingGap)
            assertFalse(gap.isApproximate)
            assertNull(gap.highlight)
        }
        assertNull(map.locationForCanonical(1))
        assertNull(map.locationForCanonical(9))
        assertNotNull(map.canonicalAt(0, 1_500)?.highlight)
    }

    @Test fun explicitTimeOnlySuffixRemainsVisible() {
        val value = "one"
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("track", "audio/track.opus", "audio/ogg", "b".repeat(64),
                10, 1_000, 0, value.length)),
            listOf(AudiobookCue("track", 0, 900, 0, 3, "chapter@0", "sentence@0:3",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 900)), AudiobookCueContract.SCHEMA_V2,
            listOf(AudiobookTimingGap("track", 900, 1_000, 3, 3)))
        val gap = requireNotNull(AudiobookCueMap(manifest, value).canonicalAt(0, 950))
        assertTrue(gap.isTimingGap)
        assertNull(gap.highlight)
    }

    private val text = "one two three. four five."
    private val secondStart = text.indexOf("four")
    private val firstEnd = secondStart - 1
    private val manifest = AudiobookCueManifest(
        "a".repeat(64), Digests.sha256(text.toByteArray()), text.length,
        listOf(
            AudiobookTrack("chapter-1", "audio/one.opus", "audio/ogg", "b".repeat(64), 10, 10_000, 0, firstEnd),
            AudiobookTrack("chapter-2", "audio/two.opus", "audio/ogg", "c".repeat(64), 10, 8_000, secondStart, text.length)
        ),
        listOf(
            AudiobookCue("chapter-1", 0, 10_000, 0, firstEnd, "chapter@0", "sentence@0:$firstEnd",
                AudiobookCueContract.SOURCE_GENERATED, 1_000),
            AudiobookCue("chapter-2", 0, 8_000, secondStart, text.length, "chapter@$secondStart",
                "sentence@$secondStart:${text.length}", AudiobookCueContract.SOURCE_GENERATED, 1_000)
        )
    )
    private val map = AudiobookCueMap(manifest, text)

    @Test fun timeMapsToCanonicalHighlightAndCanonicalMapsBackToTrackTime() {
        val current = requireNotNull(map.canonicalAt(0, 5_000))
        assertEquals(firstEnd / 2, current.canonicalOffset)
        assertNotNull(current.highlight)
        val location = requireNotNull(map.locationForCanonical(secondStart + 2))
        assertEquals(1, location.chunkIndex)
        assertEquals(1_600L, location.positionMs)
    }

    @Test fun cueGapsFailClosedToPriorOffsetWithoutInventingHighlight() {
        val gapManifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(text.toByteArray()), text.length,
            listOf(AudiobookTrack("chapter-1", "audio/one.opus", "audio/ogg", "b".repeat(64), 10, 10_000, 0, firstEnd)),
            listOf(AudiobookCue("chapter-1", 0, 4_000, 0, 3, "chapter@0", "sentence@0:$firstEnd",
                AudiobookCueContract.SOURCE_GENERATED, 1_000))
        )
        val result = requireNotNull(AudiobookCueMap(gapManifest, text).canonicalAt(0, 8_000))
        assertEquals(3, result.canonicalOffset)
        assertNull(result.highlight)
    }

    @Test fun repeatedTimeSeeksCrossTrackBoundaries() {
        val forward = map.seekBy(0, 9_000, 10_000)
        assertEquals(RewindTarget(1, 8_000), forward)
        val backward = map.seekBy(forward.chunkIndex, forward.positionMs, -10_000)
        assertEquals(RewindTarget(0, 8_000), backward)
        val backwardAgain = map.seekBy(backward.chunkIndex, backward.positionMs, -10_000)
        assertEquals(RewindTarget(0, 0), backwardAgain)
    }

    @Test fun exactContiguousCanonicalBoundarySelectsTheNextTrack() {
        val contiguousText = "abcdef"
        val contiguous = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(contiguousText.toByteArray()), contiguousText.length,
            listOf(
                AudiobookTrack("one", "audio/one.opus", "audio/ogg", "b".repeat(64), 10, 3_000, 0, 3),
                AudiobookTrack("two", "audio/two.opus", "audio/ogg", "c".repeat(64), 10, 3_000, 3, 6)
            ),
            listOf(
                AudiobookCue("one", 0, 3_000, 0, 3, "chapter@0", "sentence@0:3",
                    AudiobookCueContract.SOURCE_GENERATED, 1_000),
                AudiobookCue("two", 0, 3_000, 3, 6, "chapter@3", "sentence@3:6",
                    AudiobookCueContract.SOURCE_GENERATED, 1_000)
            )
        )
        assertEquals(RewindTarget(1, 0), AudiobookCueMap(contiguous, contiguousText).locationForCanonical(3))
    }

    @Test fun whitespaceOnlyCanonicalGapMovesToTheNextCoveredCue() {
        assertEquals(RewindTarget(1, 0), map.locationForCanonical(firstEnd))
    }

    @Test fun uncoveredCanonicalProseDoesNotSnapToAnUnrelatedCue() {
        val partialText = "one OMIT two"
        val second = partialText.indexOf("two")
        val partial = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(partialText.toByteArray()), partialText.length,
            listOf(AudiobookTrack(
                "partial", "audio/partial.opus", "audio/ogg", "b".repeat(64), 10, 2_000,
                0, partialText.length
            )),
            listOf(
                AudiobookCue("partial", 0, 1_000, 0, 3, "chapter@0", "sentence@0:${partialText.length}",
                    AudiobookCueContract.SOURCE_GENERATED, 1_000),
                AudiobookCue("partial", 1_000, 2_000, second, partialText.length, "chapter@0",
                    "sentence@0:${partialText.length}", AudiobookCueContract.SOURCE_GENERATED, 1_000)
            )
        )
        assertNull(AudiobookCueMap(partial, partialText).locationForCanonical(5))
    }

    @Test fun uncoveredEmojiDoesNotSnapToAnUnrelatedCue() {
        val partialText = "one \uD83D\uDE00 two"
        val second = partialText.indexOf("two")
        val partial = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(partialText.toByteArray()), partialText.length,
            listOf(AudiobookTrack(
                "partial", "audio/partial.opus", "audio/ogg", "b".repeat(64), 10, 2_000,
                0, partialText.length
            )),
            listOf(
                AudiobookCue("partial", 0, 1_000, 0, 3, "chapter@0", "sentence@0:${partialText.length}",
                    AudiobookCueContract.SOURCE_GENERATED, 1_000),
                AudiobookCue("partial", 1_000, 2_000, second, partialText.length, "chapter@0",
                    "sentence@0:${partialText.length}", AudiobookCueContract.SOURCE_GENERATED, 1_000)
            )
        )
        assertNull(AudiobookCueMap(partial, partialText).locationForCanonical(4))
    }

    @Test fun v2WordTimeAndSeekSnapToWordOnsetInsteadOfInterpolatingCharacters() {
        val value = "alpha beta"
        val cueMap = AudiobookCueMap(v2WordManifest(value, 6, 10), value)

        val position = requireNotNull(cueMap.canonicalAt(0, 500))
        assertEquals(0, position.canonicalOffset)
        assertEquals(WordRange(0, 5), position.highlight)
        assertEquals(RewindTarget(0, 0), cueMap.locationForCanonical(3))
        assertEquals(RewindTarget(0, 1_000), cueMap.locationForCanonical(8))
    }

    @Test fun v2PunctuationAndWhitespaceGapSnapsForwardAndTimeGapStaysAtConfirmedWordEnd() {
        val value = "alpha.\u201D  beta"
        val second = value.indexOf("beta")
        val cueMap = AudiobookCueMap(v2WordManifest(value, second, value.length, secondStartMs = 1_500), value)

        assertEquals(RewindTarget(0, 1_500), cueMap.locationForCanonical(6))
        assertEquals(RewindTarget(0, 0), cueMap.resumeLocationForCanonical(5))
        val timeGap = requireNotNull(cueMap.canonicalAt(0, 1_250))
        assertEquals(5, timeGap.canonicalOffset)
        assertNull(timeGap.highlight)
        assertEquals(false, timeGap.isTimingGap)
    }

    @Test fun boundedLexicalGapInterpolatesDisplayButKeepsThePriorVerifiedBoundary() {
        val value = "alpha X, beta"
        val second = value.indexOf("beta")
        val cueMap = AudiobookCueMap(v2WordManifest(value, second, value.length, secondStartMs = 1_500), value)

        val gap = requireNotNull(cueMap.canonicalAt(0, 1_250))
        assertEquals(6, gap.canonicalOffset)
        assertEquals(WordRange(6, 7), gap.highlight)
        assertEquals(5, gap.confirmedCanonicalOffset)
        assertEquals(5, gap.confirmedWordEnd)
        assertEquals(true, gap.isApproximate)
        assertEquals(RewindTarget(0, 1_000), cueMap.locationForCanonical(6))
        assertEquals(RewindTarget(0, 1_500), cueMap.locationForCanonical(7))
        assertNull(cueMap.locationForCanonical(5))
        assertEquals(RewindTarget(0, 0), cueMap.resumeLocationForCanonical(5))
        val next = requireNotNull(cueMap.canonicalAt(0, 1_500))
        assertEquals(9, next.canonicalOffset)
        assertEquals(WordRange(9, 13), next.highlight)
        assertEquals(9, next.confirmedCanonicalOffset)
        assertEquals(13, next.confirmedWordEnd)
        assertEquals(false, next.isApproximate)
    }

    @Test fun multiwordGapAdvancesDisplayWithoutAdvancingTheConfirmedAskBoundary() {
        val value = "alpha one two three four beta"
        val beta = value.indexOf("beta")
        val cueMap = AudiobookCueMap(v2WordManifest(value, beta, value.length, secondStartMs = 5_000), value)

        listOf(
            1_500L to WordRange(6, 9),
            2_500L to WordRange(10, 13),
            3_500L to WordRange(14, 19),
            4_500L to WordRange(20, 24)
        ).forEach { (timeMs, displayedWord) ->
            val position = requireNotNull(cueMap.canonicalAt(0, timeMs))
            assertEquals(displayedWord, position.highlight)
            assertEquals(5, position.confirmedCanonicalOffset)
            assertEquals(5, position.confirmedWordEnd)
            assertEquals(true, position.isApproximate)
        }
        assertEquals(RewindTarget(0, 1_000), cueMap.locationForCanonical(6))
        assertEquals(RewindTarget(0, 2_000), cueMap.locationForCanonical(10))
        assertEquals(RewindTarget(0, 3_000), cueMap.locationForCanonical(14))
        assertEquals(RewindTarget(0, 4_000), cueMap.locationForCanonical(20))

        val reanchored = requireNotNull(cueMap.canonicalAt(0, 5_000))
        assertEquals(WordRange(beta, value.length), reanchored.highlight)
        assertEquals(beta, reanchored.confirmedCanonicalOffset)
        assertEquals(value.length, reanchored.confirmedWordEnd)
        assertEquals(false, reanchored.isApproximate)
    }

    @Test fun unboundedSuffixDoesNotExtrapolateOrBecomeSeekable() {
        val value = "alpha X"
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("one", "audio/one.opus", "audio/ogg", "b".repeat(64),
                10, 2_000, 0, value.length)),
            listOf(AudiobookCue("one", 0, 1_000, 0, 5,
                "chapter@0", "sentence@0:${value.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500)),
            AudiobookCueContract.SCHEMA_V2
        )
        val cueMap = AudiobookCueMap(manifest, value)

        val suffix = requireNotNull(cueMap.canonicalAt(0, 1_500))
        assertEquals(5, suffix.canonicalOffset)
        assertEquals(5, suffix.confirmedCanonicalOffset)
        assertNull(suffix.highlight)
        assertEquals(true, suffix.isTimingGap)
        assertNull(cueMap.locationForCanonical(6))
    }

    @Test fun freshResumeStartsTrackZeroWithoutClaimingTheFirstAcceptedCue() {
        val value = "X alpha"
        val first = value.indexOf("alpha")
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("one", "audio/one.opus", "audio/ogg", "b".repeat(64),
                10, 1_000, 0, value.length)),
            listOf(AudiobookCue("one", 500, 1_000, first, value.length,
                "chapter@0", "sentence@0:${value.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500)),
            AudiobookCueContract.SCHEMA_V2
        )
        val cueMap = AudiobookCueMap(manifest, value)

        val beforeFirstCue = requireNotNull(cueMap.canonicalAt(0, 0))
        assertEquals(0, beforeFirstCue.canonicalOffset)
        assertEquals(0, beforeFirstCue.confirmedCanonicalOffset)
        assertNull(beforeFirstCue.highlight)
        assertEquals(true, beforeFirstCue.isTimingGap)
        assertNull(cueMap.locationForCanonical(0))
        assertEquals(RewindTarget(0, 0), cueMap.resumeLocationForCanonical(0))
        assertEquals(RewindTarget(0, 0), cueMap.resumeLocationForCanonical(1))
        assertEquals(RewindTarget(0, 500), cueMap.resumeLocationForCanonical(first))
    }

    @Test fun multiTrackLeadingProseResumeRestartsTheFirstTrack() {
        val value = "lead-in alpha beta gamma"
        val first = value.indexOf("alpha")
        val later = value.indexOf("gamma")
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(
                AudiobookTrack("one", "audio/one.opus", "audio/ogg", "b".repeat(64), 10, 1_000, 0, later),
                AudiobookTrack("two", "audio/two.opus", "audio/ogg", "c".repeat(64), 10, 500, later, value.length)
            ),
            listOf(
                AudiobookCue("one", 400, 1_000, first, later,
                    "chapter@0", "sentence@0:$later",
                    AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500),
                AudiobookCue("two", 0, 500, later, value.length,
                    "chapter@$later", "sentence@$later:${value.length}",
                    AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500)
            ),
            AudiobookCueContract.SCHEMA_V2
        )
        val cueMap = AudiobookCueMap(manifest, value)

        assertEquals(RewindTarget(0, 0), cueMap.resumeLocationForCanonical(first - 1))
        assertEquals(RewindTarget(0, 400), cueMap.resumeLocationForCanonical(first))
        assertEquals(RewindTarget(1, 0), cueMap.resumeLocationForCanonical(later))
    }

    @Test fun v1PunctuationGapStillFailsClosed() {
        val value = "alpha. beta"
        val second = value.indexOf("beta")
        val legacy = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("one", "audio/one.opus", "audio/ogg", "b".repeat(64),
                10, 2_000, 0, value.length)),
            listOf(
                AudiobookCue("one", 0, 1_000, 0, 5, "chapter@0", "sentence@0:${value.length}",
                    AudiobookCueContract.SOURCE_ALIGNED, 950),
                AudiobookCue("one", 1_000, 2_000, second, value.length, "chapter@0",
                    "sentence@0:${value.length}", AudiobookCueContract.SOURCE_ALIGNED, 950)
            )
        )
        assertNull(AudiobookCueMap(legacy, value).locationForCanonical(5))
    }

    @Test fun v2TrailingPunctuationSeeksToTrackEndWithoutReplayingTheLastWord() {
        val value = "alpha."
        val manifest = AudiobookCueManifest(
            "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
            listOf(AudiobookTrack("one", "audio/one.opus", "audio/ogg", "b".repeat(64),
                10, 1_000, 0, value.length)),
            listOf(AudiobookCue(
                "one", 0, 1_000, 0, 5, "chapter@0", "sentence@0:${value.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500
            )),
            AudiobookCueContract.SCHEMA_V2
        )
        val cueMap = AudiobookCueMap(manifest, value)

        assertEquals(RewindTarget(0, 1_000), cueMap.locationForCanonical(5))
        val ended = requireNotNull(cueMap.canonicalAt(0, 1_000))
        assertEquals(5, ended.canonicalOffset)
        assertNull(ended.highlight)
    }

    private fun v2WordManifest(
        value: String,
        secondStart: Int,
        secondEnd: Int,
        secondStartMs: Long = 1_000
    ) = AudiobookCueManifest(
        "a".repeat(64), Digests.sha256(value.toByteArray()), value.length,
        listOf(AudiobookTrack(
            "one", "audio/one.opus", "audio/ogg", "b".repeat(64), 10,
            secondStartMs + 1_000, 0, value.length
        )),
        listOf(
            AudiobookCue("one", 0, 1_000, 0, 5, "chapter@0", "sentence@0:${value.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500),
            AudiobookCue("one", secondStartMs, secondStartMs + 1_000, secondStart, secondEnd,
                "chapter@0", "sentence@0:${value.length}",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500)
        ),
        AudiobookCueContract.SCHEMA_V2
    )
}
