package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderLocationTrailTest {
    @Test fun backwardAndForwardRestoreVisitedLocations() {
        val trail = ReaderLocationTrail().visit(10, 20).visit(20, 30)
        assertEquals(20, trail.back().currentOffset)
        assertEquals(10, trail.back().back().currentOffset)
        assertEquals(30, trail.back().back().forward().forward().currentOffset)
        assertFalse(trail.canGoForward)
    }

    @Test fun branchingDoesNotMutateTheOriginalHistory() {
        val original = ReaderLocationTrail().visit(10, 20).visit(20, 30)
        val branched = original.back().visit(20, 40)
        assertEquals(listOf(10, 20, 40), branched.offsets)
        assertEquals(listOf(10, 20, 30), original.offsets)
        assertEquals(20, branched.back().currentOffset)
    }

    @Test fun ordinaryReadingBetweenJumpsKeepsTheActualOrigin() {
        val trail = ReaderLocationTrail().visit(10, 20).visit(25, 70)
        assertEquals(25, trail.back().currentOffset)
        assertEquals(20, trail.back().back().currentOffset)
        assertEquals(trail, trail.visit(70, 70))
        assertEquals(ReaderLocationTrail(), ReaderLocationTrail().back().forward())
    }

    @Test fun forwardReturnsToActualVisiblePositionBeforeBack() {
        val trail = ReaderLocationTrail().visit(10, 20).visit(20, 30).captureCurrent(35)
        assertEquals(20, trail.back().currentOffset)
        assertEquals(35, trail.back().forward().currentOffset)
    }
}
