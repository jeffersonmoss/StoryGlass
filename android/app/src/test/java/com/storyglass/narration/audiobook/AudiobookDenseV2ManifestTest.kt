package com.storyglass.narration.audiobook

import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AudiobookDenseV2ManifestTest {
    @Test fun streamsThreeHundredThousandCompactWordCuesWithinManifestLimit() {
        val count = 300_001
        val editionId = "a".repeat(64)
        val canonicalSha = "b".repeat(64)
        val bytes = ByteArrayOutputStream().also { output ->
            OutputStreamWriter(output, Charsets.UTF_8).use { writer ->
                writer.append("{\"schema\":\"").append(AudiobookCueContract.SCHEMA_V2)
                    .append("\",\"editionId\":\"").append(editionId)
                    .append("\",\"canonicalSha256\":\"").append(canonicalSha)
                    .append("\",\"canonicalLength\":").append(count.toString())
                    .append(",\"tracks\":[{\"trackId\":\"track-1\",\"relativePath\":\"audio/track.opus\",")
                    .append("\"mediaType\":\"audio/ogg\",\"sha256\":\"").append("c".repeat(64))
                    .append("\",\"byteLength\":1,\"durationMs\":").append(count.toString())
                    .append(",\"canonicalStart\":0,\"canonicalEndExclusive\":").append(count.toString())
                    .append("}],\"cues\":[")
                repeat(count) { index ->
                    if (index > 0) writer.append(',')
                    writer.append("[0,").append(index.toString()).append(',').append((index + 1).toString())
                        .append(',').append(index.toString()).append(',').append((index + 1).toString())
                        .append(",0,0,").append(count.toString()).append(",500]")
                }
                writer.append("]}")
            }
        }.toByteArray()

        assertTrue(bytes.size < AudiobookCueContract.MAX_MANIFEST_BYTES)
        val decoded = requireNotNull(AudiobookCueManifestCodec.decode(
            bytes, editionId, canonicalSha, count
        ))
        assertEquals(AudiobookCueContract.SCHEMA_V2, decoded.schemaVersion)
        assertEquals(count, decoded.cues.size)
        assertSame(decoded.cues.first().chapterId, decoded.cues.last().chapterId)
        assertSame(decoded.cues.first().sentenceId, decoded.cues.last().sentenceId)
    }
}
