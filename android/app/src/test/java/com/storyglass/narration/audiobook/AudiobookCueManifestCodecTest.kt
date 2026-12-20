package com.storyglass.narration.audiobook

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class AudiobookCueManifestCodecTest {
    private val editionId = "a".repeat(64)
    private val canonicalSha = "b".repeat(64)

    @Test fun roundTripPreservesCodecNeutralTracksAndCanonicalCues() {
        val expected = manifest()
        val actual = AudiobookCueManifestCodec.decode(
            AudiobookCueManifestCodec.encode(expected), editionId, canonicalSha, 200
        )
        requireNotNull(actual)
        assertEquals(expected.tracks, actual.tracks)
        assertEquals(expected.cues, actual.cues)
        assertEquals(3_000L, actual.totalDurationMs)
        assertEquals(AudiobookCueContract.SCHEMA_V1, actual.schemaVersion)
    }

    @Test fun compactV2RoundTripHasExplicitRawAcousticScoreSemantics() {
        val expected = v2Manifest()
        val encoded = AudiobookCueManifestCodec.encode(expected)
        val json = encoded.toString(Charsets.UTF_8)
        assertTrue(json.contains("\"schema\":\"${AudiobookCueContract.SCHEMA_V2}\""))
        assertTrue(json.contains("\"cues\":[[0,0,1000,0,80,0,0,200,731]"))
        assertFalse(json.contains("confidencePermille"))
        assertFalse(json.contains(AudiobookCueContract.SOURCE_ASR_CTC_WORD))

        val actual = requireNotNull(AudiobookCueManifestCodec.decode(encoded, editionId, canonicalSha, 200))
        assertEquals(AudiobookCueContract.SCHEMA_V2, actual.schemaVersion)
        assertEquals(expected.cues, actual.cues)
        assertEquals(AudiobookCueScoreSemantics.RAW_CTC_TOKEN_EMISSION_MEAN,
            actual.cues.first().scoreSemantics)
        assertEquals(731, actual.cues.first().acousticScorePermille)
    }

    @Test fun v2RoundTripPreservesExplicitTimingGaps() {
        val expected = v2Manifest().withTimingGap()
        val encoded = AudiobookCueManifestCodec.encode(expected)
        assertTrue(encoded.toString(Charsets.UTF_8).contains("\"timingGaps\":[[0,1000,2000,80,120]]"))
        val actual = requireNotNull(AudiobookCueManifestCodec.decode(encoded, editionId, canonicalSha, 200))
        assertEquals(expected.timingGaps, actual.timingGaps)
        val root = JSONObject(encoded.toString(Charsets.UTF_8))
        val gaps = root.remove("timingGaps")
        val reordered = ("{\"timingGaps\":" + gaps.toString() + "," + root.toString().drop(1)).toByteArray()
        assertEquals(expected.timingGaps,
            requireNotNull(AudiobookCueManifestCodec.decode(reordered, editionId, canonicalSha, 200)).timingGaps)
    }

    @Test fun malformedTimingGapFailsClosed() {
        val encoded = AudiobookCueManifestCodec.encode(v2Manifest().withTimingGap())
        fun mutated(start: Int, end: Int, canonicalStart: Int, canonicalEnd: Int): ByteArray {
            val root = JSONObject(encoded.toString(Charsets.UTF_8))
            val gap = root.getJSONArray("timingGaps").getJSONArray(0)
            gap.put(1, start).put(2, end).put(3, canonicalStart).put(4, canonicalEnd)
            return root.toString().toByteArray()
        }
        assertNull(AudiobookCueManifestCodec.decode(mutated(500, 2_000, 80, 120), editionId, canonicalSha, 200))
        assertNull(AudiobookCueManifestCodec.decode(mutated(1_000, 2_000, 0, 120), editionId, canonicalSha, 200))
        assertNull(AudiobookCueManifestCodec.decode(mutated(1_000, 2_000, 80, 200), editionId, canonicalSha, 200))
        assertNull(AudiobookCueManifestCodec.decode(mutated(1_100, 1_900, 80, 120), editionId, canonicalSha, 200))
    }

    @Test fun retainedExplicitGapPackagesFailClosedAtGapMidpoints() {
        val raw = System.getenv("STORYGLASS_EXPLICIT_GAP_PACKAGES")
        assumeTrue(!raw.isNullOrBlank())
        val entries = JSONArray(raw)
        for (index in 0 until entries.length()) {
            val item = entries.getJSONObject(index)
            val packageFile = File(item.getString("packagePath"))
            val canonicalFile = File(item.getString("canonicalPath"))
            ZipFile(packageFile).use { zip ->
                val manifestBytes = zip.getInputStream(zip.getEntry("manifest.json")).use { it.readBytes() }
                val root = JSONObject(manifestBytes.toString(Charsets.UTF_8))
                val actual = requireNotNull(AudiobookCueManifestCodec.decode(
                    manifestBytes, root.getString("editionId"), root.getString("canonicalSha256"),
                    root.getInt("canonicalLength")
                ))
                val map = AudiobookCueMap(actual, canonicalFile.readText())
                for (gap in actual.timingGaps) {
                    val trackIndex = actual.tracks.indexOfFirst { it.trackId == gap.trackId }
                    val midpoint = (gap.startMs + gap.endMs) / 2
                    val position = requireNotNull(map.canonicalAt(trackIndex, midpoint))
                    assertTrue(position.isTimingGap)
                    assertNull(position.highlight)
                    assertFalse(position.isApproximate)
                    if (gap.canonicalEndExclusive > gap.canonicalStart) {
                        assertNull(map.locationForCanonical(
                            gap.canonicalStart + (gap.canonicalEndExclusive - gap.canonicalStart) / 2
                        ))
                    }
                }
                for (cue in actual.cues) {
                    val trackIndex = actual.tracks.indexOfFirst { it.trackId == cue.trackId }
                    val position = requireNotNull(map.canonicalAt(trackIndex, (cue.startMs + cue.endMs) / 2))
                    assertFalse(position.isTimingGap)
                    assertNotNull(position.highlight)
                }
            }
        }
    }

    @Test fun identityMismatchAndUnknownFieldsFailClosed() {
        val encoded = AudiobookCueManifestCodec.encode(manifest())
        assertNull(AudiobookCueManifestCodec.decode(encoded, "c".repeat(64), canonicalSha, 200))
        assertNull(AudiobookCueManifestCodec.decode(encoded, editionId, "d".repeat(64), 200))
        assertNull(AudiobookCueManifestCodec.decode(encoded, editionId, canonicalSha, 199))
        val withUnknown = JSONObject(encoded.toString(Charsets.UTF_8)).put("untrusted", true).toString().toByteArray()
        assertNull(AudiobookCueManifestCodec.decode(withUnknown, editionId, canonicalSha, 200))
    }

    @Test fun unsafePathsHashesAndNonMonotonicCuesAreRejected() {
        fun mutated(block: (JSONObject) -> Unit): ByteArray {
            val root = JSONObject(AudiobookCueManifestCodec.encode(manifest()).toString(Charsets.UTF_8))
            block(root)
            return root.toString().toByteArray()
        }
        val unsafePath = mutated { it.getJSONArray("tracks").getJSONObject(0)
            .put("relativePath", "../chapter-01.opus") }
        val badHash = mutated { it.getJSONArray("tracks").getJSONObject(0)
            .put("sha256", "not-a-hash") }
        val overlapping = mutated { it.getJSONArray("cues").getJSONObject(1)
            .put("startMs", 900) }
        assertNull(AudiobookCueManifestCodec.decode(unsafePath, editionId, canonicalSha, 200))
        assertNull(AudiobookCueManifestCodec.decode(badHash, editionId, canonicalSha, 200))
        assertNull(AudiobookCueManifestCodec.decode(overlapping, editionId, canonicalSha, 200))
    }

    @Test fun strictStreamingParserRejectsDuplicateMissingWrongNumericAndTrailingData() {
        val encoded = AudiobookCueManifestCodec.encode(v2Manifest()).toString(Charsets.UTF_8)
        fun decode(value: String) = AudiobookCueManifestCodec.decode(
            value.toByteArray(), editionId, canonicalSha, 200
        )
        assertNull(decode(encoded.replaceFirst("\"schema\":", "\"schema\":\"${AudiobookCueContract.SCHEMA_V2}\",\"schema2\":")))
        assertNull(decode(encoded.replaceFirst("\"schema\":", "\"schema\":\"${AudiobookCueContract.SCHEMA_V2}\",\"schema\":")))
        assertNull(decode(encoded.replaceFirst("\"canonicalLength\":200,", "")))
        assertNull(decode(encoded.replaceFirst(",731]", ",731.0]")))
        assertNull(decode(encoded.replaceFirst(",731]", ",2147483648]")))
        assertNull(decode("$encoded true"))
        assertNull(AudiobookCueManifestCodec.decode(
            encoded.toByteArray() + byteArrayOf(0xc3.toByte()), editionId, canonicalSha, 200
        ))
    }

    @Test fun v2DeduplicatesRepeatedChapterAndSentenceStrings() {
        val actual = requireNotNull(AudiobookCueManifestCodec.decode(
            AudiobookCueManifestCodec.encode(v2Manifest()), editionId, canonicalSha, 200
        ))
        assertSame(actual.cues[0].chapterId, actual.cues[1].chapterId)
        assertSame(actual.cues[0].sentenceId, actual.cues[1].sentenceId)
    }

    @Test fun v1ConfidenceFloorAndV2RawAcousticRangeRemainDistinct() {
        fun cue(source: String, score: Int) = AudiobookCue(
            "chapter-01", 0, 1_000, 0, 200, "chapter@0", "sentence@0:200", source, score
        )
        assertTrue(runCatching { cue(AudiobookCueContract.SOURCE_ALIGNED, 949) }.isFailure)
        assertTrue(runCatching { cue(AudiobookCueContract.SOURCE_ASR_CTC_WORD, 249) }.isFailure)
        val raw = cue(AudiobookCueContract.SOURCE_ASR_CTC_WORD, 500)
        assertEquals(AudiobookCueScoreSemantics.RAW_CTC_TOKEN_EMISSION_MEAN, raw.scoreSemantics)
        assertTrue(runCatching {
            AudiobookCueManifest(
                editionId, canonicalSha, 200,
                listOf(AudiobookTrack("chapter-01", "audio/chapter.opus", "audio/ogg",
                    "c".repeat(64), 1, 1_000, 0, 200)),
                listOf(raw), AudiobookCueContract.SCHEMA_V1
            )
        }.isFailure)
    }

    private fun manifest() = AudiobookCueManifest(
        editionId,
        canonicalSha,
        200,
        listOf(
            AudiobookTrack("chapter-01", "audio/chapter-01.opus", "audio/ogg", "c".repeat(64), 1_000, 3_000, 0, 200)
        ),
        listOf(
            AudiobookCue("chapter-01", 0, 1_000, 0, 80, "chapter@0", "sentence@0:80",
                AudiobookCueContract.SOURCE_GENERATED, 1_000),
            AudiobookCue("chapter-01", 1_000, 3_000, 80, 200, "chapter@0", "sentence@80:200",
                AudiobookCueContract.SOURCE_GENERATED, 1_000)
        )
    )

    private fun v2Manifest() = AudiobookCueManifest(
        editionId,
        canonicalSha,
        200,
        listOf(AudiobookTrack(
            "chapter-01", "audio/chapter-01.opus", "audio/ogg", "c".repeat(64),
            1_000, 3_000, 0, 200
        )),
        listOf(
            AudiobookCue("chapter-01", 0, 1_000, 0, 80, "chapter@0", "sentence@0:200",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 731),
            AudiobookCue("chapter-01", 1_000, 3_000, 80, 200, "chapter@0", "sentence@0:200",
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, 612)
        ),
        AudiobookCueContract.SCHEMA_V2
    )

    private fun AudiobookCueManifest.withTimingGap() = AudiobookCueManifest(
        editionId, canonicalSha256, canonicalLength, tracks,
        listOf(cues[0], cues[1].copy(startMs = 2_000, canonicalStart = 120)), schemaVersion,
        listOf(AudiobookTimingGap("chapter-01", 1_000, 2_000, 80, 120))
    )
}
