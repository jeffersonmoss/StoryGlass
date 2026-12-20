package com.storyglass.narration.playback.progress

class ProgressCheckpoint(
    private val minimumIntervalMs: Long = 2_000L,
    private val sink: (Position) -> Unit
) {
    data class Position(
        val bookId: String,
        val readingOffset: Int,
        val confirmedOffset: Int,
        val narrationAdvancing: Boolean,
        val observedAtEpochMs: Long
    )
    private var lastWritten: Position? = null
    private var lastWriteAtMs: Long = Long.MIN_VALUE

    fun observe(
        bookId: String, rawOffset: Int, confirmedOffset: Int, canonicalLength: Int,
        nowMs: Long, narrationAdvancing: Boolean, final: Boolean = false
    ): Boolean {
        val length = canonicalLength.coerceAtLeast(0)
        val position = Position(bookId, rawOffset.coerceIn(0, length), confirmedOffset.coerceIn(0, length),
            narrationAdvancing, nowMs)
        if (position.copy(observedAtEpochMs = 0) == lastWritten?.copy(observedAtEpochMs = 0)) return false
        val due = lastWritten?.bookId != bookId || lastWriteAtMs == Long.MIN_VALUE || nowMs - lastWriteAtMs >= minimumIntervalMs
        if (!final && !due) return false
        sink(position)
        lastWritten = position
        lastWriteAtMs = nowMs
        return true
    }
}
