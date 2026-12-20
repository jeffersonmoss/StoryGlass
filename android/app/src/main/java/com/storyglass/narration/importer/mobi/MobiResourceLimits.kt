package com.storyglass.narration.importer.mobi

import java.io.IOException

/** StoryGlass ceilings applied to untrusted Palm database records and decoded text. */
internal data class ReaderResourceLimits(
    val maxMobiRecords: Int = 20_000,
    val maxMobiRecordBytes: Long = 64L * 1024 * 1024,
    val maxMobiIndexRecordBytes: Long = 16L * 1024 * 1024,
    val maxMobiReadAggregateBytes: Long = 256L * 1024 * 1024,
    val maxMobiTextBytes: Long = 32L * 1024 * 1024,
    val maxMobiHuffDictionaryBytes: Long = 32L * 1024 * 1024,
    val maxMobiIndexEntries: Int = 100_000,
    val maxMobiIndexValues: Int = 250_000,
    val maxMobiTagxEntries: Int = 1_024,
    val maxMobiCncxEntries: Int = 100_000,
    val maxMobiCncxBytes: Long = 32L * 1024 * 1024,
    val maxKf8Parts: Int = 20_000,
    val maxKf8Fragments: Int = 250_000,
    val maxKf8PartBytes: Long = 32L * 1024 * 1024,
    val maxKf8AssembledBytes: Long = 64L * 1024 * 1024,
    val maxKf8FlowAggregateBytes: Long = 64L * 1024 * 1024
) {
    init {
        require(maxMobiRecords > 0)
        require(maxMobiRecordBytes in 1..Int.MAX_VALUE.toLong())
        require(maxMobiIndexRecordBytes in 1..Int.MAX_VALUE.toLong())
        require(maxMobiReadAggregateBytes > 0)
        require(maxMobiTextBytes in 1..Int.MAX_VALUE.toLong())
        require(maxMobiHuffDictionaryBytes in 1..Int.MAX_VALUE.toLong())
        require(maxMobiIndexEntries > 0 && maxMobiIndexValues > 0 && maxMobiTagxEntries > 0)
        require(maxMobiCncxEntries > 0 && maxMobiCncxBytes > 0)
        require(maxKf8Parts > 0 && maxKf8Fragments > 0)
        require(maxKf8PartBytes in 1..Int.MAX_VALUE.toLong())
        require(maxKf8AssembledBytes > 0 && maxKf8FlowAggregateBytes > 0)
    }

    companion object { val DEFAULT = ReaderResourceLimits() }
}

internal enum class ResourceLimitKind { ENTRY_COUNT, ACTUAL_AGGREGATE, ENTRY_SIZE }

internal class ResourceLimitException(
    val kind: ResourceLimitKind,
    message: String
) : IOException(message)

internal fun Throwable.rethrowIfResourceLimit() {
    var current: Throwable? = this
    repeat(8) {
        if (current is ResourceLimitException) throw current
        val next = current?.cause
        if (next == null || next === current) return
        current = next
    }
}
