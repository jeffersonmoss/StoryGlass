package com.storyglass.narration.reader

import java.io.File
import java.nio.ByteBuffer
import java.util.zip.DeflaterOutputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class OfflineDictionaryTest {
    private fun zipped(bytes: ByteArray): ByteArray {
        val stream = ByteArrayOutputStream()
        DeflaterOutputStream(stream).use { it.write(bytes) }
        return stream.toByteArray()
    }
    private fun lookup(word: String, payload: ByteArray): List<DictionaryEntry> {
        val block = zipped(payload)
        val dataAt = 4 + 4 * 4097
        val indexAt = dataAt + block.size
        val bucket = zipped("café\t$dataAt,${block.size},0,${payload.size}\n".toByteArray())
        return OfflineDictionary.lookup(word) { at, length ->
            when (at) {
                0 -> "SGD1".toByteArray()
                dataAt -> block
                indexAt -> bucket
                // Deliberately return the same bucket even when the key differs.
                else -> ByteBuffer.allocate(length).putInt(indexAt).putInt(indexAt + bucket.size).array()
            }
        }
    }

    @Test fun exactKeysEvenInsideSameBucketAndUnicodePossessive() {
        val bytes = "café\tka-FAY\tExample text".toByteArray()
        assertEquals("Example text", lookup("‘CAFE\u0301’s’", bytes).single().definition)
        assertTrue(lookup("caf", bytes).isEmpty())
        assertTrue(lookup("caféine", bytes).isEmpty())
        assertTrue(OfflineDictionary.lookup("x".repeat(129)) { _, _ -> error("unexpected IO") }.isEmpty())
    }

    @Test fun rejectsCorruptAndOverlargeInputBeforeRendering() {
        assertTrue(runCatching { OfflineDictionary.lookup("word") { _, _ -> ByteArray(4) } }.isFailure)
        assertTrue(runCatching { lookup("café", ByteArray(65537)) }.isFailure)
    }

}
