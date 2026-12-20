package com.storyglass.narration.playback.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressCheckpointTest {
    private fun ProgressCheckpoint.observe(offset: Int, length: Int, now: Long, final: Boolean = false) =
        observe("book", offset, offset, length, now, false, final)

    @Test fun writesDistinctClampedProgressNoMoreOftenThanTwoSecondsAndFinalizesBoundaries() {
        val writes = mutableListOf<Int>()
        val checkpoint = ProgressCheckpoint { writes.add(it.readingOffset) }
        assertTrue(checkpoint.observe(-4, 100, 0))
        assertFalse(checkpoint.observe(0, 100, 100))
        assertFalse(checkpoint.observe(25, 100, 1_999))
        assertTrue(checkpoint.observe(25, 100, 2_000))
        assertFalse(checkpoint.observe(25, 100, 4_000, final = true))
        assertTrue(checkpoint.observe(200, 100, 4_001, final = true))
        assertEquals(listOf(0, 25, 100), writes)
    }

    @Test fun finalPauseTransitionBackAndShutdownCheckpointsAreDistinct() {
        val writes = mutableListOf<Int>()
        val checkpoint = ProgressCheckpoint { writes.add(it.readingOffset) }
        checkpoint.observe(10, 100, 0, final = true)
        checkpoint.observe(11, 100, 1, final = true)
        checkpoint.observe(12, 100, 2, final = true)
        checkpoint.observe(13, 100, 3, final = true)
        assertEquals(listOf(10, 11, 12, 13), writes)
    }

    @Test fun sparseAnchorDoesNotFreezeReadingProgressAndPauseFlushesLatestEstimate() {
        val writes = mutableListOf<ProgressCheckpoint.Position>()
        val checkpoint = ProgressCheckpoint(sink = writes::add)
        checkpoint.observe("book", 100, 80, 1_000, 0, true)
        assertFalse(checkpoint.observe("book", 300, 80, 1_000, 1_000, true))
        assertTrue(checkpoint.observe("book", 500, 80, 1_000, 2_000, true))
        assertTrue(checkpoint.observe("book", 550, 80, 1_000, 2_050, true, final = true))
        assertEquals(listOf(100, 500, 550), writes.map { it.readingOffset })
        assertEquals(listOf(80, 80, 80), writes.map { it.confirmedOffset })
        assertEquals(2_050L, writes.last().observedAtEpochMs)
    }

    @Test fun bookChangesAndPlaybackTakeoverAreNotDeduplicatedAgainstPausedState() {
        val writes = mutableListOf<ProgressCheckpoint.Position>()
        val checkpoint = ProgressCheckpoint(sink = writes::add)
        checkpoint.observe("first", 50, 40, 100, 0, false)
        assertTrue(checkpoint.observe("first", 50, 40, 100, 1, true, final = true))
        assertTrue(checkpoint.observe("second", 50, 40, 100, 2, true))
        assertEquals(listOf("first", "first", "second"), writes.map { it.bookId })
    }
}
