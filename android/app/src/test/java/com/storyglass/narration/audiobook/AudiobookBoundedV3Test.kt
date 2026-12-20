package com.storyglass.narration.audiobook

import com.storyglass.narration.core.WordRange
import com.storyglass.narration.playback.imported.RewindTarget
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AudiobookBoundedV3Test {
    private val text = "one two three four five six seven eight nine ten"
    private val edition = "a".repeat(64)
    private val canonical = "b".repeat(64)
    private val split = text.indexOf("six")

    private fun manifest(gap: Boolean = false) = AudiobookCueManifest(
        edition, canonical, text.length,
        listOf(AudiobookTrack("track", "audio/book.opus", "audio/ogg", "c".repeat(64),
            100, 22_000, 0, text.length)),
        listOf(cue(0, 1_000, 0, 3), cue(21_000, 22_000, text.indexOf("ten"), text.length)),
        AudiobookCueContract.SCHEMA_V3,
        if (gap) listOf(AudiobookTimingGap("track", 1_000, 21_000, 3, text.indexOf("ten"))) else emptyList(),
        AudiobookGenerationTiming("d".repeat(64), "e".repeat(64), "f".repeat(64), 24_000,
            listOf(AudiobookGenerationSpan("track", 0, 240_000, 0, split - 1),
                AudiobookGenerationSpan("track", 288_000, 528_000, split, text.length))))

    private fun cue(start: Long, end: Long, first: Int, last: Int) = AudiobookCue(
        "track", start, end, first, last, "chapter@0", "sentence@0:${text.length}",
        AudiobookCueContract.SOURCE_ASR_CTC_WORD, 700)

    private fun withCues(
        cues: List<AudiobookCue>,
        gaps: List<AudiobookTimingGap> = emptyList()
    ): AudiobookCueManifest {
        val base = manifest()
        return AudiobookCueManifest(edition, canonical, text.length, base.tracks, cues,
            base.schemaVersion, gaps, base.generationTiming)
    }

    @Test fun roundTripKeepsMeasuredWordsAndSeparateIntegerPcmBounds() {
        val expected = manifest()
        val actual = requireNotNull(AudiobookCueManifestCodec.decode(
            AudiobookCueManifestCodec.encode(expected), edition, canonical, text.length))
        assertEquals(expected.cues, actual.cues)
        assertEquals(expected.generationTiming!!.spans, actual.generationTiming!!.spans)
        assertEquals(24_000, actual.generationTiming.sampleRate)
        assertEquals(AudiobookCueScoreSemantics.RAW_CTC_TOKEN_EMISSION_MEAN, actual.cues[0].scoreSemantics)
    }

    @Test fun estimatesStayInsideCurrentRequestAndNeverAdvanceConfirmedSpoilerPosition() {
        val map = AudiobookCueMap(manifest(), text)
        val approximate = requireNotNull(map.canonicalAt(0, 7_000))
        assertTrue(approximate.isApproximate)
        assertFalse(approximate.isTimingGap)
        assertEquals(3, approximate.confirmedCanonicalOffset)
        assertEquals(3, approximate.confirmedWordEnd)
        assertTrue(requireNotNull(approximate.highlight).endExclusive < split)
        assertEquals(WordRange(text.indexOf("ten"), text.length), map.canonicalAt(0, 21_500)!!.highlight)
        assertFalse(map.canonicalAt(0, 21_500)!!.isApproximate)
    }

    @Test fun pcmSilenceDoesNotInventSpokenWordsOrAdvanceToNextRequest() {
        val position = requireNotNull(AudiobookCueMap(manifest(), text).canonicalAt(0, 11_000))
        assertNull(position.highlight)
        assertEquals(3, position.confirmedCanonicalOffset)
        assertEquals(split - 1, position.canonicalOffset)
        assertTrue(position.isApproximate)
        assertFalse(position.isTimingGap)
    }

    @Test fun backwardAndForwardSeekUseCurrentChunkAndPreserveExactMeasuredCueSeek() {
        val map = AudiobookCueMap(manifest(), text)
        val fourth = text.indexOf("four")
        val target = requireNotNull(map.locationForCanonical(fourth))
        assertTrue(target.positionMs in 1_000..9_999)
        assertEquals(fourth, map.canonicalAt(target.chunkIndex, target.positionMs)!!.highlight!!.start)
        assertEquals(RewindTarget(0, 21_000), map.locationForCanonical(text.indexOf("ten")))
        assertEquals(RewindTarget(0, 0), map.resumeLocationForCanonical(0))
        assertEquals(RewindTarget(0, 12_000), map.locationForCanonical(split - 1))
        assertEquals(RewindTarget(0, 12_000), map.resumeLocationForCanonical(split - 1))
        assertTrue(map.canonicalAt(0, 17_000)!!.canonicalOffset > map.canonicalAt(0, 5_000)!!.canonicalOffset)
    }

    @Test fun integerInverseSeekDoesNotRoundToThePreviousWord() {
        val map = AudiobookCueMap(manifest(), text)
        for (word in listOf("two", "three", "four", "five", "six", "seven", "eight", "nine")) {
            val offset = text.indexOf(word)
            val target = requireNotNull(map.locationForCanonical(offset))
            assertEquals(word, offset, map.canonicalAt(target.chunkIndex, target.positionMs)!!.highlight!!.start)
        }
    }

    @Test fun exactBoundGenerationResolvesMeasuredGapWithoutAdvancingConfirmation() {
        val map = AudiobookCueMap(manifest(true), text)
        val position = map.canonicalAt(0, 7_000)!!
        assertFalse(position.isTimingGap)
        assertTrue(position.isApproximate)
        assertNotNull(position.highlight)
        assertEquals(3, position.confirmedCanonicalOffset)
        assertEquals(3, position.confirmedWordEnd)
        val target = requireNotNull(map.resumeLocationForCanonical(text.indexOf("four")))
        assertEquals(text.indexOf("four"), map.canonicalAt(0, target.positionMs)!!.highlight!!.start)
        // The PCM silence and the explicit gap between the two spans still fail closed.
        assertTrue(map.canonicalAt(0, 11_000)!!.isTimingGap)
        assertNull(map.canonicalAt(0, 11_000)!!.highlight)
        assertNull(map.locationForCanonical(split - 1))
    }

    @Test fun conflictingCueAtToleranceStaysEncodedButCannotDriveDisplaySeekOrConfirmation() {
        val base = manifest()
        val early = cue(10_000, 10_500, split, split + 3)
        val m = withCues(listOf(base.cues.first(), early, base.cues.last()))
        val decoded = requireNotNull(AudiobookCueManifestCodec.decode(
            AudiobookCueManifestCodec.encode(m), edition, canonical, text.length))
        assertEquals(m.cues, decoded.cues)
        assertEquals(setOf(early), decoded.suppressedCues)
        val map = AudiobookCueMap(decoded, text)
        assertNull(map.canonicalAt(0, 10_250)!!.highlight)
        assertEquals(3, map.canonicalAt(0, 12_250)!!.confirmedWordEnd)
        assertEquals(RewindTarget(0, 12_000), map.locationForCanonical(split))
        assertTrue(map.canonicalAt(0, 12_250)!!.isApproximate)

        val gap = AudiobookTimingGap("track", early.endMs, base.cues.last().startMs,
            early.canonicalEndExclusive, base.cues.last().canonicalStart)
        val withGap = AudiobookCueMap(withCues(m.cues, listOf(gap)), text)
        assertTrue(withGap.canonicalAt(0, 12_250)!!.isApproximate)
        assertFalse(withGap.canonicalAt(0, 12_250)!!.isTimingGap)
        assertEquals(3, withGap.canonicalAt(0, 12_250)!!.confirmedWordEnd)
        assertNotNull(withGap.locationForCanonical(text.indexOf("seven")))
    }

    @Test fun toleranceChecksBothEndpointsInTheOriginalPcmClock() {
        val base = manifest()
        val four = text.indexOf("four")
        fun withMiddle(middle: AudiobookCue) = withCues(listOf(base.cues.first(), middle, base.cues.last()))
        val late = cue(11_500, 12_000, four, four + 4)
        assertEquals(setOf(late), withMiddle(late).suppressedCues)
        assertThrows(IllegalArgumentException::class.java) {
            withMiddle(cue(11_500, 12_001, four, four + 4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            withMiddle(cue(9_999, 10_500, split, split + 3))
        }
    }

    @Test fun strictVersioningRejectsMissingUnknownDuplicateAndWrongTypedGenerationMetadata() {
        val encoded = AudiobookCueManifestCodec.encode(manifest()).toString(Charsets.UTF_8)
        fun decode(value: String) = AudiobookCueManifestCodec.decode(value.toByteArray(), edition, canonical, text.length)
        assertNull(decode(JSONObject(encoded).apply { remove("generationTiming") }.toString()))
        assertNull(decode(encoded.replace(AudiobookCueContract.SCHEMA_V3, AudiobookCueContract.SCHEMA_V2)))
        assertNull(decode(encoded.replace("\"sampleRate\":24000", "\"sampleRate\":24000.0")))
        assertNull(decode(encoded.replace("\"sampleRate\":24000", "\"sampleRate\":24000,\"sampleRate\":24000")))
        assertNull(decode(JSONObject(encoded).apply { getJSONObject("generationTiming").put("wordPerfect", true) }.toString()))
    }

    @Test fun invalidClockOverlapCanonicalConflictAndUnboundedRequestsFailClosed() {
        val encoded = AudiobookCueManifestCodec.encode(manifest()).toString(Charsets.UTF_8)
        fun rejected(change: (JSONObject) -> Unit) {
            val root = JSONObject(encoded); change(root)
            assertNull(AudiobookCueManifestCodec.decode(root.toString().toByteArray(), edition, canonical, text.length))
        }
        rejected { it.getJSONObject("generationTiming").put("sampleRate", 0) }
        rejected {
            it.getJSONArray("cues").getJSONArray(0).put(3, 20).put(4, 23)
            it.getJSONObject("generationTiming").getJSONArray("spans").getJSONArray(0)
                .put(1, 48_000).put(2, 96_000).put(4, 10)
        }
        rejected {
            it.getJSONArray("cues").getJSONArray(0).put(2, 500)
            it.getJSONObject("generationTiming").put("spans",
                org.json.JSONArray("[[0,48024,96000,0,3],[0,96000,144000,4,7]]"))
        }
        rejected { it.getJSONObject("generationTiming").getJSONArray("spans").getJSONArray(1).put(1, 200_000) }
        rejected { it.getJSONObject("generationTiming").getJSONArray("spans").getJSONArray(0).put(3, 1) }
        rejected {
            it.getJSONArray("tracks").getJSONObject(0).put("durationMs", 400_000)
            val spans = it.getJSONObject("generationTiming").getJSONArray("spans")
            spans.getJSONArray(0).put(2, 8_000_000); spans.remove(1)
        }
    }

    @Test fun surrogateSafeRangesAndUnboundPrefixAreNotGuessed() {
        val unicode = "😀 one two three"
        val start = unicode.indexOf("one")
        val m = AudiobookCueManifest(edition, canonical, unicode.length,
            listOf(AudiobookTrack("track", "audio/book.opus", "audio/ogg", "c".repeat(64), 1, 10_000, 0, unicode.length)),
            listOf(AudiobookCue("track", 9_000, 10_000, unicode.indexOf("three"), unicode.length,
                "chapter@0", "sentence@0:${unicode.length}", AudiobookCueContract.SOURCE_ASR_CTC_WORD, 700)),
            AudiobookCueContract.SCHEMA_V3, generationTiming = AudiobookGenerationTiming(
                "d".repeat(64), "e".repeat(64), "f".repeat(64), 24_000,
                listOf(AudiobookGenerationSpan("track", 48_000, 240_000, start, unicode.length))))
        val map = AudiobookCueMap(m, unicode)
        assertNull(map.canonicalAt(0, 1_000)!!.highlight)
        assertNull(map.locationForCanonical(1))
        assertTrue(map.canonicalAt(0, 5_000)!!.highlight!!.start >= start)
        assertEquals(RewindTarget(0, 2_000), map.resumeLocationForCanonical(start))
    }

    @Test fun unboundOpeningUsesMeasuredPairsAndStopsAtTheFirstVerifiedSpan() {
        val base = manifest()
        val fourth = text.indexOf("four")
        val openingCues = listOf(base.cues.first(), cue(5_000, 5_500, fourth, fourth + 4), base.cues.last())
        val timing = base.generationTiming!!
        val bounded = AudiobookCueManifest(edition, canonical, text.length, base.tracks, openingCues,
            base.schemaVersion, generationTiming = AudiobookGenerationTiming(timing.sourceSha256,
                timing.bindingSha256, timing.handoffSha256, timing.sampleRate, listOf(timing.spans.last())))
        val old = AudiobookCueManifest(edition, canonical, text.length, base.tracks, openingCues,
            AudiobookCueContract.SCHEMA_V2)
        val v3 = AudiobookCueMap(bounded, text)
        val v2 = AudiobookCueMap(old, text)
        for (time in 0L until 5_500 step 100) assertEquals(v2.canonicalAt(0, time), v3.canonicalAt(0, time))
        val fifth = text.indexOf("five")
        val target = requireNotNull(v3.locationForCanonical(fifth))
        assertTrue(target.positionMs in 5_500 until 12_000)
        assertEquals(fifth, v3.canonicalAt(0, target.positionMs)!!.highlight!!.start)
        assertEquals(fourth + 4, v3.canonicalAt(0, 11_999)!!.confirmedWordEnd)
        assertEquals(fifth, v3.canonicalAt(0, 11_999)!!.canonicalOffset)
        assertEquals(split, v3.canonicalAt(0, 12_000)!!.canonicalOffset)
        assertEquals(RewindTarget(0, 12_000), v3.locationForCanonical(split))
    }

}
