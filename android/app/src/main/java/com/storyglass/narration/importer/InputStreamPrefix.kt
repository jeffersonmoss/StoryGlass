package com.storyglass.narration.importer

import java.io.InputStream

internal fun InputStream.readAtMost(maxBytes: Int): ByteArray {
    require(maxBytes >= 0)
    if (maxBytes == 0) return ByteArray(0)
    val bytes = ByteArray(maxBytes)
    var offset = 0
    while (offset < maxBytes) {
        val count = read(bytes, offset, maxBytes - offset)
        when {
            count < 0 -> break
            count == 0 -> {
                val next = read()
                if (next < 0) break
                bytes[offset++] = next.toByte()
            }
            else -> offset += count
        }
    }
    return if (offset == maxBytes) bytes else bytes.copyOf(offset)
}
