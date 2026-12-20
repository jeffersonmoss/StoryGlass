package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderBookScrollbarMathTest {
    @Test fun `thumb span uses visible canonical characters rather than pixels`() {
        assertEquals(275, ReaderBookScrollbarMath.canonicalSpan(1_200, 1_475, 10_000))
        assertEquals(0, ReaderBookScrollbarMath.canonicalSpan(1_475, 1_200, 10_000))
        assertEquals(0, ReaderBookScrollbarMath.canonicalSpan(null, 1_475, 10_000))
        assertEquals(4, ReaderBookScrollbarMath.canonicalSpan(0, 8, 4))
    }

    @Test fun `offset and thumb mapping include both book endpoints`() {
        assertEquals(0f, ReaderBookScrollbarMath.fraction(0, 1_000))
        assertEquals(1f, ReaderBookScrollbarMath.fraction(1_000, 1_000))
        assertEquals(0, ReaderBookScrollbarMath.thumbTopPx(0, 1_000, 500, 50))
        assertEquals(450, ReaderBookScrollbarMath.thumbTopPx(1_000, 1_000, 500, 50))
        assertEquals(0, ReaderBookScrollbarMath.offsetAt(25f, 500, 50, 1_000))
        assertEquals(1_000, ReaderBookScrollbarMath.offsetAt(475f, 500, 50, 1_000))
    }

    @Test fun `only thumb touches qualify and a drag keeps the original finger grab offset`() {
        assertTrue(!ReaderBookScrollbarMath.isTouchOnThumb(99.9f, 100, 48))
        assertTrue(ReaderBookScrollbarMath.isTouchOnThumb(100f, 100, 48))
        assertTrue(ReaderBookScrollbarMath.isTouchOnThumb(148f, 100, 48))
        assertTrue(!ReaderBookScrollbarMath.isTouchOnThumb(148.1f, 100, 48))

        // The finger starts 12 px below the thumb center; preserving that offset keeps
        // the thumb under the same part of the finger instead of snapping to its center.
        assertEquals(
            251,
            ReaderBookScrollbarMath.offsetForFinger(
                yPx = 150f,
                fingerToThumbCenterPx = 12f,
                trackHeightPx = 500,
                thumbHeightPx = 50,
                length = 1_000
            )
        )
        assertEquals(
            1_000,
            ReaderBookScrollbarMath.offsetForFinger(
                yPx = 500f,
                fingerToThumbCenterPx = 12f,
                trackHeightPx = 500,
                thumbHeightPx = 50,
                length = 1_000
            )
        )
    }

    @Test fun `mapping clamps offsets and remains bounded for degenerate geometry`() {
        assertEquals(0f, ReaderBookScrollbarMath.fraction(-4, 100))
        assertEquals(1f, ReaderBookScrollbarMath.fraction(200, 100))
        assertEquals(0, ReaderBookScrollbarMath.offsetAt(200f, 40, 48, 100))
        assertEquals(0, ReaderBookScrollbarMath.thumbTopPx(80, 100, 40, 48))
        assertEquals(0, ReaderBookScrollbarMath.offsetAt(40f, 0, 48, 100))
        assertEquals(0f, ReaderBookScrollbarMath.fraction(50, 0))
        assertTrue(ReaderBookScrollbarMath.thumbTopPx(50, 100, 100, 48) in 0..52)
    }

    @Test fun `visibility starts hidden and uses a resettable two point five second idle deadline`() {
        val visibility = ReaderScrollbarVisibilityState(0 to 0)
        assertTrue(!visibility.isVisible(0L, dragging = false))
        assertEquals(0L, visibility.millisUntilHidden(0L))
        assertEquals(0L, visibility.millisUntilHidden(100L))
        assertTrue(visibility.onScrollPositionChanged(0 to 1, 100L, enabled = true))
        assertEquals(2_500L, visibility.millisUntilHidden(100L))
        assertTrue(visibility.isVisible(2_599L, dragging = false))
        assertTrue(!visibility.onScrollPositionChanged(0 to 1, 1_500L, enabled = true))
        assertTrue(visibility.onScrollPositionChanged(0 to 2, 1_500L, enabled = true))
        assertTrue(visibility.isVisible(3_999L, dragging = false))
        assertTrue(!visibility.isVisible(4_000L, dragging = false))
    }

    @Test fun `disabled movement updates the baseline without showing on eligibility alone`() {
        val visibility = ReaderScrollbarVisibilityState(0 to 0)
        assertTrue(!visibility.onScrollPositionChanged(0 to 1, 100L, enabled = false))
        assertTrue(!visibility.isVisible(100L, dragging = false))
        assertTrue(!visibility.onScrollPositionChanged(0 to 1, 200L, enabled = true))
        assertTrue(!visibility.isVisible(200L, dragging = false))
        assertTrue(visibility.onScrollPositionChanged(0 to 2, 300L, enabled = true))
    }

    @Test fun `active drag keeps the rail visible after idle deadline and release restarts it`() {
        val visibility = ReaderScrollbarVisibilityState(0 to 0)
        visibility.onScrollPositionChanged(1 to 0, 100L, enabled = true)
        assertTrue(visibility.isVisible(5_100L, dragging = true))
        assertTrue(!visibility.isVisible(5_100L, dragging = false))
        visibility.restartAfterInteraction(5_100L)
        assertTrue(visibility.isVisible(7_599L, dragging = false))
        assertTrue(!visibility.isVisible(7_600L, dragging = false))
    }
}
