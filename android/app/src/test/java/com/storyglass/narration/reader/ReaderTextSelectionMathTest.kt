package com.storyglass.narration.reader

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTextSelectionMathTest {
    @Test fun `word selection uses canonical offsets in later repeated paragraphs`() {
        val canonical = "A repeated tale.\n\nA repeated tale."
        val paragraphs = CanonicalParagraphs.from(canonical)
        val later = paragraphs[1]
        val repeatedAt = 2

        val selection = ReaderTextSelectionMath.wordAt(later, repeatedAt)

        assertEquals("repeated", canonical.substring(selection!!.startUtf16, selection.endUtf16))
        assertEquals(later.start + repeatedAt, selection.startUtf16)
        assertEquals(canonical.lastIndexOf("repeated"), selection.startUtf16)
        assertNull(ReaderTextSelectionMath.wordAt(later, 1))
    }

    @Test fun caretJustPastTheLastLetterSelectsThatWordOnTouch() {
        val paragraph = CanonicalParagraphs.from("One two.").single()
        assertEquals(ReaderTextSelection(0, 3), ReaderTextSelectionMath.wordAtTouch(paragraph, 3))
        assertEquals(ReaderTextSelection(4, 7), ReaderTextSelectionMath.wordAtTouch(paragraph, 7))
        assertEquals(ReaderTextSelection(4, 7), ReaderTextSelectionMath.wordAtTouch(paragraph, 8))
    }

    @Test fun `word selection and normalization preserve surrogate pairs`() {
        val canonical = "a😀café tail"
        val paragraphs = CanonicalParagraphs.from(canonical)
        val paragraph = paragraphs.single()

        assertEquals("café", ReaderTextSelectionMath.wordAt(paragraph, 4)?.let {
            canonical.substring(it.startUtf16, it.endUtf16)
        })
        assertNull(ReaderTextSelectionMath.wordAt(paragraph, 2))
        assertEquals(
            ReaderTextSelection(1, 4),
            ReaderTextSelectionMath.normalized(ReaderTextSelection(2, 4), canonical)
        )
        assertEquals(
            ReaderTextSelection(0, 3),
            ReaderTextSelectionMath.normalized(ReaderTextSelection(0, 2), canonical)
        )
    }

    @Test fun `start and end handles remain codepoint safe and cannot cross`() {
        val canonical = "a😀bc"
        val selected = ReaderTextSelection(1, 4)

        assertEquals(ReaderTextSelection(1, 4), ReaderTextSelectionMath.withStart(selected, 2, canonical))
        assertEquals(ReaderTextSelection(3, 4), ReaderTextSelectionMath.withStart(selected, 99, canonical))
        assertEquals(ReaderTextSelection(1, 3), ReaderTextSelectionMath.withEnd(selected, 2, canonical))
        assertEquals(ReaderTextSelection(1, 3), ReaderTextSelectionMath.withEnd(selected, -10, canonical))
        assertEquals(ReaderTextSelection(1, canonical.length), ReaderTextSelectionMath.withEnd(selected, 99, canonical))
    }

    @Test fun `handle math shrinks and expands across paragraph boundaries`() {
        val canonical = "alpha beta\n\ngamma delta"
        val startOfSecond = canonical.indexOf("gamma")
        val selection = ReaderTextSelection(6, 10)

        val expanded = ReaderTextSelectionMath.withEnd(selection, startOfSecond + 5, canonical)
        assertEquals("beta\n\ngamma", canonical.substring(expanded.startUtf16, expanded.endUtf16))
        val shrunk = ReaderTextSelectionMath.withEnd(expanded, startOfSecond, canonical)
        assertEquals("beta\n\n", canonical.substring(shrunk.startUtf16, shrunk.endUtf16))

        val movedStart = ReaderTextSelectionMath.withStart(expanded, startOfSecond + 1, canonical)
        assertEquals("amma", canonical.substring(movedStart.startUtf16, movedStart.endUtf16))
    }

    @Test fun `selection state tracks drag and clears selection and active handle`() {
        val state = ReaderTextSelectionState()
        val selection = ReaderTextSelection(2, 8)

        state.beginDrag(ReaderSelectionHandle.Start, Offset(20f, 30f))
        assertNull(state.draggingHandle)
        state.select(selection)
        state.beginDrag(ReaderSelectionHandle.End, Offset(Float.NaN, 30f))
        assertEquals(ReaderSelectionHandle.End, state.draggingHandle)
        assertEquals(Offset(0f, 30f), state.dragPoint)
        state.dragBy(Offset(25f, -15f))
        assertEquals(Offset(25f, 15f), state.dragPoint)
        state.endDrag()
        assertNull(state.draggingHandle)

        state.beginDrag(ReaderSelectionHandle.Start, Offset(3f, 4f))
        state.clear()
        assertNull(state.selection)
        assertNull(state.draggingHandle)
        state.update(selection)
        assertNull(state.selection)
    }

    @Test fun `coordinate math is finite clamped and keeps selection menu in bounds`() {
        assertEquals(0f, ReaderTextSelectionMath.safeCoordinate(Float.NaN), 0f)
        assertEquals(ReaderTextSelectionMath.MAX_COORDINATE_PX, ReaderTextSelectionMath.safeCoordinate(Float.POSITIVE_INFINITY), 0f)
        assertEquals(-ReaderTextSelectionMath.MAX_COORDINATE_PX, ReaderTextSelectionMath.safeCoordinate(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(ReaderTextSelectionMath.MAX_COORDINATE_PX, ReaderTextSelectionMath.safeCoordinate(1_000_000f), 0f)
        assertEquals(
            Offset(ReaderTextSelectionMath.MAX_COORDINATE_PX, -ReaderTextSelectionMath.MAX_COORDINATE_PX),
            ReaderTextSelectionMath.safePoint(Offset(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY))
        )

        val topLeft = ReaderTextSelectionMath.menuTopLeft(
            startTop = 100f, endBottom = 140f, anchorX = 318f,
            menuWidth = 200f, menuHeight = 64f, boxWidth = 320f, boxHeight = 480f,
            gap = 8f, handleReserve = 20f
        )
        assertEquals(112f, topLeft.x, 0f)
        assertEquals(28f, topLeft.y, 0f)
        assertTrue(topLeft.x >= 0f && topLeft.x + 200f <= 320f)
        assertTrue(topLeft.y >= 0f && topLeft.y + 64f <= 480f)

        val below = ReaderTextSelectionMath.menuTopLeft(
            startTop = 20f, endBottom = 80f, anchorX = 160f,
            menuWidth = 200f, menuHeight = 64f, boxWidth = 320f, boxHeight = 480f,
            gap = 8f, handleReserve = 20f
        )
        assertEquals(108f, below.y, 0f)
    }

    @Test fun `edge scroll math is directional bounded and inert away from edges`() {
        assertEquals(-12f, ReaderTextSelectionMath.edgeScrollStepPx(0f, 400f, 56f, 12f), 0f)
        assertEquals(0f, ReaderTextSelectionMath.edgeScrollStepPx(200f, 400f, 56f, 12f), 0f)
        assertEquals(12f, ReaderTextSelectionMath.edgeScrollStepPx(400f, 400f, 56f, 12f), 0f)
        assertEquals(-12f, ReaderTextSelectionMath.edgeScrollStepPx(Float.NEGATIVE_INFINITY, 400f, 56f, 12f), 0f)
        assertEquals(0f, ReaderTextSelectionMath.edgeScrollStepPx(10f, 0f, 56f, 12f), 0f)
        assertEquals(0f, ReaderTextSelectionMath.edgeScrollStepPx(10f, 400f, 0f, 12f), 0f)
    }
}
