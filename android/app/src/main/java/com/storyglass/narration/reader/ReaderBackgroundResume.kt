package com.storyglass.narration.reader

/**
 * The first frame after unlocking may still contain the book row from before the lock.
 * Consume a return only on a changed listening checkpoint or a deliberate reader gesture.
 */
internal class ReaderBackgroundResume {
    private data class Position(val reading: Int, val confirmed: Int, val manual: Boolean)
    private var departure: Position? = null

    fun leave(readingOffset: Int, confirmedOffset: Int, manualReading: Boolean) {
        if (departure == null) departure = Position(readingOffset, confirmedOffset, manualReading)
    }

    fun cancel() { departure = null }

    fun observe(foreground: Boolean, readingOffset: Int, confirmedOffset: Int, manualReading: Boolean): Int? {
        if (!foreground) {
            leave(readingOffset, confirmedOffset, manualReading)
            return null
        }
        val before = departure ?: return null
        if (before == Position(readingOffset, confirmedOffset, manualReading)) return null
        cancel()
        // The visual estimate can be much closer to the sound than a sparse confirmed anchor.
        return readingOffset.takeUnless { manualReading }
    }
}
