package com.storyglass.narration.playback.imported

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedChunksTest {
    @Test fun chunksAreContiguousBoundedAndPreferParagraphSentenceWordThenCodePoint() {
        val paragraph = "a".repeat(35) + "\n\n" + "b".repeat(20)
        val chunks = ImportedChunker.chunk(paragraph, 40)
        assertEquals(37, chunks.first().endExclusive)
        assertEquals(paragraph, chunks.joinToString("") { it.text })
        assertTrue(chunks.all { it.text.length <= 40 })

        val sentence = "x".repeat(22) + ". " + "y".repeat(25)
        assertEquals(24, ImportedChunker.chunk(sentence, 40).first().endExclusive)
        val words = "z".repeat(22) + " " + "q".repeat(25)
        assertEquals(23, ImportedChunker.chunk(words, 40).first().endExclusive)

        val surrogate = "a".repeat(9) + "🙂" + "b".repeat(12)
        val tiny = ImportedChunker.chunk(surrogate, 10)
        assertEquals(surrogate, tiny.joinToString("") { it.text })
        assertTrue(tiny.none { it.text.last().isHighSurrogate() || it.text.first().isLowSurrogate() })
    }

    @Test fun delimiterFreeLongTextRemainsBoundedToEachChunkWindow() {
        val text = "x".repeat(8_000_000)

        val chunks = ImportedChunker.chunk(text, ImportedChunker.OPERATIONAL_TARGET_UTF16)

        assertEquals(text.length, chunks.sumOf { it.text.length })
        assertEquals((text.length + ImportedChunker.OPERATIONAL_TARGET_UTF16 - 1) /
            ImportedChunker.OPERATIONAL_TARGET_UTF16, chunks.size)
        assertTrue(chunks.all { it.text.length <= ImportedChunker.OPERATIONAL_TARGET_UTF16 })
    }

    @Test fun boundarySelectionMatchesV1ReferenceAtGreedySliceEdges() {
        val cases = listOf(
            "x".repeat(24) + ". " + "x".repeat(12) + "\n\n\n" + "y".repeat(50),
            "x".repeat(22) + " " + "x".repeat(15) + ".  " + "y".repeat(50),
            "x".repeat(22) + " " + "x".repeat(15) + "   " + "y".repeat(50),
            "x".repeat(19) + "\n\n\n" + "y".repeat(50),
            "x".repeat(19) + " " .repeat(4) + "y".repeat(50),
            "x".repeat(18) + ".\u201d  " + "y".repeat(50),
            "x".repeat(18) + "!\u00a0" + "y".repeat(50),
            "x".repeat(18) + "?\t\n" + "y".repeat(50),
            "x".repeat(18) + "🙂  " + "y".repeat(50)
        )

        cases.forEach { text ->
            val actual = ImportedChunker.chunk(text, 40).map { it.endExclusive }
            assertEquals(legacyChunkEnds(text, 40), actual)
        }
    }

    private fun legacyChunkEnds(text: String, ttsMaximum: Int): List<Int> {
        val maximum = minOf(ttsMaximum, ImportedChunker.HARD_MAX_UTF16, ImportedChunker.OPERATIONAL_TARGET_UTF16)
        val ends = mutableListOf<Int>()
        var start = 0
        while (start < text.length) {
            val hardEnd = (start + maximum).coerceAtMost(text.length)
            val safeEnd = if (hardEnd in 1 until text.length &&
                text[hardEnd - 1].isHighSurrogate() && text[hardEnd].isLowSurrogate()) hardEnd - 1 else hardEnd
            val end = if (hardEnd == text.length) hardEnd else {
                val latterHalf = start + (safeEnd - start) / 2
                fun lastMatch(regex: Regex): Int? = regex.findAll(text, start)
                    .map { it.range.last + 1 }
                    .takeWhile { it <= safeEnd }
                    .lastOrNull { it >= latterHalf }
                lastMatch(Regex("\\n\\n+"))
                    ?: lastMatch(Regex("[.!?][\\\"'’”)]*\\s+"))
                    ?: lastMatch(Regex("\\s+"))
                    ?: safeEnd
            }
            ends += end
            start = end
        }
        return ends
    }

    @Test fun chunkIdentityBindsEditionCanonicalBoundsProfileSubdigestLocaleEngineAndVoice() {
        val chunk = ImportedChunk(0, 0, 4, "text")
        val voice = ImportedVoiceProfile("en-US", "engine", "1", "voice")
        val baseline = ImportedChunkIdentity.digest("edition", "canonical", chunk, voice)
        assertEquals(64, baseline.length)
        assertNotEquals(baseline, ImportedChunkIdentity.digest("other", "canonical", chunk, voice))
        assertNotEquals(baseline, ImportedChunkIdentity.digest("edition", "other", chunk, voice))
        assertNotEquals(baseline, ImportedChunkIdentity.digest("edition", "canonical", chunk.copy(text = "tent"), voice))
        assertNotEquals(baseline, ImportedChunkIdentity.digest("edition", "canonical", chunk, voice.copy(voiceName = "other")))
        assertNotEquals(baseline, ImportedChunkIdentity.digest("edition", "canonical", chunk, voice.copy(engineVersion = "2")))
        assertNotEquals(baseline, ImportedChunkIdentity.digest("edition", "canonical", chunk, voice.copy(localeTag = "en-GB")))
    }
}
