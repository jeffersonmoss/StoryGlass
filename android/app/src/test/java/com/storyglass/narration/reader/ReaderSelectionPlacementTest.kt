package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Placement runs in dp with unit = 1, so each expectation reads straight from the selection spec. */
class ReaderSelectionPlacementTest {
    private val phone = SelectionViewport(0f, 0f, 360f, 640f)

    @Test fun `card width follows viewport and switches at 320`() {
        assertEquals(328f, ReaderSelectionPlacement.cardWidth(412f), 0f)
        assertEquals(308f, ReaderSelectionPlacement.cardWidth(340f), 0f)
        assertEquals(304f, ReaderSelectionPlacement.cardWidth(320f), 0f)
        assertEquals(284f, ReaderSelectionPlacement.cardWidth(300f), 0f)
        assertEquals(0f, ReaderSelectionPlacement.cardWidth(4f), 0f)
    }

    @Test fun `strip turns vertical only when its horizontal footprint cannot fit`() {
        assertEquals(SelectionStripOrientation.Horizontal, ReaderSelectionPlacement.orientation(168f))
        assertEquals(SelectionStripOrientation.Vertical, ReaderSelectionPlacement.orientation(167f))
        val narrow = ReaderSelectionPlacement.place(SelectionViewport(0f, 0f, 160f, 640f), 300f, 340f, 80f, null)
        assertEquals(SelectionStripOrientation.Vertical, narrow.orientation)
        assertEquals(56f, narrow.strip.width, 0f)
        assertEquals(152f, narrow.strip.height, 0f)
    }

    @Test fun `card above and strip below, both centered on the handle midpoint`() {
        val placed = ReaderSelectionPlacement.place(phone, 300f, 340f, 180f, 100f)
        val card = placed.card!!
        assertEquals(300f - 8f - 100f, card.y, 0f)
        assertEquals(180f - 164f, card.x, 0f)
        assertEquals(328f, card.width, 0f)
        assertEquals(340f + 8f, placed.strip.y, 0f)
        assertEquals(180f - 76f, placed.strip.x, 0f)
        assertEquals(152f, placed.strip.width, 0f)
        assertEquals(56f, placed.strip.height, 0f)
        assertTrue(!placed.pinned)
    }

    @Test fun `swaps to card below and strip above when only that arrangement fits`() {
        // above = 100 - 16 = 84 holds the strip, not the 100 unit card.
        val placed = ReaderSelectionPlacement.place(phone, 100f, 140f, 180f, 100f)
        assertEquals(148f, placed.card!!.y, 0f)
        assertEquals(100f - 8f - 56f, placed.strip.y, 0f)
    }

    @Test fun `otherwise strip reserves a fitting side and card takes the larger capped opposite slot`() {
        // above = 184, below = 174; the natural card (300) is capped at min(40% of 640, 220) = 220.
        val placed = ReaderSelectionPlacement.place(phone, 200f, 450f, 180f, 300f)
        assertEquals(458f, placed.strip.y, 0f)
        val card = placed.card!!
        assertEquals(184f, card.height, 0f)
        assertEquals(200f - 8f - 184f, card.y, 0f)
        assertTrue(card.bottom <= 200f && card.y >= phone.top)
    }

    @Test fun `card height never exceeds 40 percent of a short viewport`() {
        val short = SelectionViewport(0f, 0f, 360f, 400f)
        val placed = ReaderSelectionPlacement.place(short, 300f, 320f, 180f, 500f)
        assertEquals(160f, placed.card!!.height, 0f)
    }

    @Test fun `a squeezed card is dropped but a short status card is kept`() {
        // above = 44: too small for a squeezed 100 unit card, enough for a 41 unit status card.
        assertNull(ReaderSelectionPlacement.place(phone, 60f, 560f, 180f, 100f).card)
        assertEquals(568f, ReaderSelectionPlacement.place(phone, 60f, 560f, 180f, 100f).strip.y, 0f)
        assertEquals(41f, ReaderSelectionPlacement.place(phone, 60f, 560f, 180f, 41f).card!!.height, 0f)
    }

    @Test fun `strip alone goes below when it fits, else above`() {
        assertEquals(348f, ReaderSelectionPlacement.place(phone, 300f, 340f, 180f, null).strip.y, 0f)
        assertEquals(400f - 8f - 56f, ReaderSelectionPlacement.place(phone, 400f, 600f, 180f, null).strip.y, 0f)
        assertNull(ReaderSelectionPlacement.place(phone, 300f, 340f, 180f, null).card)
    }

    @Test fun `obstructed handles pin card to the top and strip to the bottom of the reader`() {
        val placed = ReaderSelectionPlacement.place(phone, 20f, 620f, 180f, 100f)
        assertTrue(placed.pinned)
        assertEquals(640f - 8f - 56f, placed.strip.y, 0f)
        assertEquals(8f, placed.card!!.y, 0f)
        assertTrue(placed.card!!.bottom + 8f <= placed.strip.y)
    }

    @Test fun `horizontal position clamps to an 8 unit inset of the safe viewport`() {
        val right = ReaderSelectionPlacement.place(phone, 300f, 340f, 2_000f, 100f)
        assertEquals(360f - 8f - 152f, right.strip.x, 0f)
        assertEquals(360f - 8f - 328f, right.card!!.x, 0f)
        val left = ReaderSelectionPlacement.place(phone, 300f, 340f, Float.NEGATIVE_INFINITY, 100f)
        assertEquals(8f, left.strip.x, 0f)
    }

    @Test fun `measures from the safe viewport, not the screen`() {
        val safe = SelectionViewport(0f, 48f, 360f, 600f)
        // T = 140 leaves above = 140 - 48 - 16 = 76: the strip fits, the 100 unit card does not.
        val placed = ReaderSelectionPlacement.place(safe, 140f, 180f, 180f, 100f)
        assertEquals(140f - 8f - 56f, placed.strip.y, 0f)
        assertEquals(188f, placed.card!!.y, 0f)
        val bounds = listOf(placed.strip, placed.card!!)
        assertTrue(bounds.all { it.y >= safe.top && it.bottom <= safe.bottom })
    }

    @Test fun `density scales every constant`() {
        val dense = SelectionViewport(0f, 0f, 1080f, 1920f)
        val placed = ReaderSelectionPlacement.place(dense, 900f, 1020f, 540f, 300f, unit = 3f)
        assertEquals(456f, placed.strip.width, 0f)
        assertEquals(168f, placed.strip.height, 0f)
        assertEquals(984f, placed.card!!.width, 0f)
        assertEquals(1020f + 24f, placed.strip.y, 0f)
    }
}
