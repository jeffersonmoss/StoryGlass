package com.storyglass.narration.reader

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderHighlightStyleTest {
    @Test fun `narration highlight changes paint without changing glyph metrics`() {
        val style = readerHighlightStyle(background = Color.Yellow, foreground = Color.Black)

        assertEquals(Color.Yellow, style.background)
        assertEquals(Color.Black, style.color)
        assertNull(style.fontWeight)
        assertNull(style.fontStyle)
        assertNull(style.fontFamily)
        assertNull(style.fontSynthesis)
        assertNull(style.fontFeatureSettings)
        assertNull(style.baselineShift)
        assertNull(style.textGeometricTransform)
        assertNull(style.textDecoration)
    }
}
