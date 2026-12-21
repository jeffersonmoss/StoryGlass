package com.storyglass.narration.reader

import kotlin.math.max
import kotlin.math.min

/** The safe reader viewport in overlay pixels: the reader box minus system bars and cutouts, never the screen. */
internal data class SelectionViewport(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

internal enum class SelectionStripOrientation { Horizontal, Vertical }

internal data class SelectionSurfaceRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    val bottom: Float get() = y + height
    val right: Float get() = x + width
}

/**
 * Where the definition card and the action strip go. [card] is null when the strip stands alone.
 * [pinned] means neither side of the selection could hold the strip, so both surfaces are
 * reserved at the top and bottom of the reader and the selection stays scrollable between them.
 */
internal data class SelectionSurfacePlacement(
    val strip: SelectionSurfaceRect,
    val orientation: SelectionStripOrientation,
    val card: SelectionSurfaceRect?,
    val pinned: Boolean
)

/**
 * Pure placement arithmetic for the selection surfaces. Every constant is in dp; [unit] is
 * pixels per dp, so the tests can run in plain dp numbers with unit = 1.
 */
internal object ReaderSelectionPlacement {
    const val CARD_MAX_WIDTH = 328f
    const val NARROW_VIEWPORT = 320f
    const val STRIP_LONG = 152f
    const val STRIP_SHORT = 56f
    const val GAP = 8f
    const val MARGIN = 16f
    const val INSET = 8f
    const val CARD_MAX_HEIGHT = 220f
    const val CARD_MAX_VIEWPORT_FRACTION = 0.4f
    /** A card squeezed below this (and below its natural height) cannot show a line, so the strip stands alone. */
    const val CARD_MIN_HEIGHT = 48f

    fun cardWidth(viewportWidth: Float, unit: Float = 1f): Float {
        val width = if (viewportWidth <= NARROW_VIEWPORT * unit) viewportWidth - 16f * unit
            else min(CARD_MAX_WIDTH * unit, viewportWidth - 32f * unit)
        return width.coerceAtLeast(0f)
    }

    /** The horizontal strip needs its full width plus the 8 dp inset on both sides. */
    fun orientation(viewportWidth: Float, unit: Float = 1f): SelectionStripOrientation =
        if (STRIP_LONG * unit <= viewportWidth - 2 * INSET * unit) SelectionStripOrientation.Horizontal
        else SelectionStripOrientation.Vertical

    fun cardHeightCap(viewport: SelectionViewport, unit: Float = 1f): Float =
        min(viewport.height * CARD_MAX_VIEWPORT_FRACTION, CARD_MAX_HEIGHT * unit).coerceAtLeast(0f)

    /**
     * [selectionTop] and [selectionBottom] (T and B) bound the visible selection lines and the
     * handle hit areas. [cardHeight] is the card's natural height, or null for no card.
     */
    fun place(
        viewport: SelectionViewport,
        selectionTop: Float,
        selectionBottom: Float,
        anchorX: Float,
        cardHeight: Float?,
        unit: Float = 1f
    ): SelectionSurfacePlacement {
        val t = ReaderTextSelectionMath.safeCoordinate(selectionTop).coerceIn(viewport.top, viewport.bottom)
        val b = ReaderTextSelectionMath.safeCoordinate(selectionBottom).coerceIn(t, viewport.bottom)
        val above = t - viewport.top - MARGIN * unit
        val below = viewport.bottom - b - MARGIN * unit
        val orientation = orientation(viewport.width, unit)
        val stripWidth = (if (orientation == SelectionStripOrientation.Horizontal) STRIP_LONG else STRIP_SHORT) * unit
        val stripHeight = (if (orientation == SelectionStripOrientation.Horizontal) STRIP_SHORT else STRIP_LONG) * unit
        val cardWidth = cardWidth(viewport.width, unit)
        val cap = cardHeightCap(viewport, unit)
        val desired = cardHeight?.let { min(ReaderTextSelectionMath.safeCoordinate(it).coerceAtLeast(0f), cap) }
        val minCard = CARD_MIN_HEIGHT * unit
        val anchor = ReaderTextSelectionMath.safeCoordinate(anchorX)

        fun x(width: Float): Float {
            val low = viewport.left + INSET * unit
            val high = max(low, viewport.right - INSET * unit - width)
            return (anchor - width / 2f).coerceIn(low, high)
        }
        fun aboveRect(width: Float, height: Float) = SelectionSurfaceRect(x(width), t - GAP * unit - height, width, height)
        fun belowRect(width: Float, height: Float) = SelectionSurfaceRect(x(width), b + GAP * unit, width, height)
        // A card squeezed below its own height and below one readable line is dropped, not clipped to nothing.
        fun card(rect: SelectionSurfaceRect?) = rect?.takeIf { it.height > 0f && it.height >= min(minCard, desired ?: 0f) }

        if (desired != null) {
            if (desired <= above && stripHeight <= below) return SelectionSurfacePlacement(
                belowRect(stripWidth, stripHeight), orientation, card(aboveRect(cardWidth, desired)), false
            )
            if (desired <= below && stripHeight <= above) return SelectionSurfacePlacement(
                aboveRect(stripWidth, stripHeight), orientation, card(belowRect(cardWidth, desired)), false
            )
        }
        // The strip takes a side it fits; the card takes the larger opposite slot.
        val stripBelowCardSlot = if (stripHeight <= below) min(above, cap) else null
        val stripAboveCardSlot = if (stripHeight <= above) min(below, cap) else null
        val stripBelow = when {
            stripBelowCardSlot == null && stripAboveCardSlot == null -> null
            stripBelowCardSlot == null -> false
            stripAboveCardSlot == null -> true
            else -> stripBelowCardSlot >= stripAboveCardSlot
        }
        if (stripBelow != null) {
            val slot = (if (stripBelow) stripBelowCardSlot else stripAboveCardSlot) ?: 0f
            val cardRect = desired?.let { min(it, slot) }?.let { height ->
                if (stripBelow) aboveRect(cardWidth, height) else belowRect(cardWidth, height)
            }
            return SelectionSurfacePlacement(
                if (stripBelow) belowRect(stripWidth, stripHeight) else aboveRect(stripWidth, stripHeight),
                orientation, card(cardRect), false
            )
        }
        // Neither side holds the strip: the handles would be covered. Reserve the reader's top and
        // bottom edges and leave the selection scrollable between them.
        val strip = SelectionSurfaceRect(x(stripWidth), viewport.bottom - INSET * unit - stripHeight, stripWidth, stripHeight)
        val roomForCard = strip.y - GAP * unit - (viewport.top + INSET * unit)
        val pinnedCard = desired?.let { min(it, roomForCard) }?.let {
            SelectionSurfaceRect(x(cardWidth), viewport.top + INSET * unit, cardWidth, it)
        }
        return SelectionSurfacePlacement(strip, orientation, card(pinnedCard), true)
    }
}
