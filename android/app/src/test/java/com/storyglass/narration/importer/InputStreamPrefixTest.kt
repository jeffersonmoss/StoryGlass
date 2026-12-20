package com.storyglass.narration.importer

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class InputStreamPrefixTest {
    @Test fun returnsExactlyTheBoundedPrefix() {
        assertArrayEquals(byteArrayOf(1, 2, 3), ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)).readAtMost(3))
    }

    @Test fun returnsShortInputWithoutPadding() {
        assertArrayEquals(byteArrayOf(1, 2), ByteArrayInputStream(byteArrayOf(1, 2)).readAtMost(4))
    }

    @Test fun toleratesAZeroLengthBulkReadWithoutLooping() {
        val input = object : InputStream() {
            private val values = byteArrayOf(7, 8)
            private var offset = 0
            private var zeroReturned = false

            override fun read(): Int = if (offset < values.size) values[offset++].toInt() and 0xff else -1

            override fun read(target: ByteArray, targetOffset: Int, length: Int): Int {
                if (!zeroReturned) {
                    zeroReturned = true
                    return 0
                }
                return super.read(target, targetOffset, length)
            }
        }
        assertArrayEquals(byteArrayOf(7, 8), input.readAtMost(4))
    }

    @Test fun rejectsNegativeBounds() {
        assertThrows(IllegalArgumentException::class.java) { ByteArrayInputStream(byteArrayOf()).readAtMost(-1) }
    }
}
