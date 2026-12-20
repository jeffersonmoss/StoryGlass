package com.storyglass.narration.caption

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionPresentationTest {
    @Test fun confirmedCaptionHasNoFutureTextAndColorsOnlyCurrentWord() {
        val frame = CaptionDisplayFrame("Book", "Before current", 7, 14, 4)
        val rendered = CaptionPresentation.text(frame, Color.Red)

        assertEquals("Before current", rendered.text)
        assertEquals(1, rendered.spanStyles.size)
        assertEquals(7, rendered.spanStyles.single().start)
        assertEquals(14, rendered.spanStyles.single().end)
    }

    @Test fun invalidWordRangeIsClampedInsideConfirmedText() {
        val rendered = CaptionPresentation.text(CaptionDisplayFrame("Book", "said", -3, 99, 1), Color.Red)

        assertEquals("said", rendered.text)
        assertEquals(0, rendered.spanStyles.single().start)
        assertEquals(4, rendered.spanStyles.single().end)
    }
}
