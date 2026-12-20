package com.storyglass.narration.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryGlassColorSchemesTest {
    @Test fun `fixed approved palettes are exact`() {
        assertEquals(0xFFF0A93B.toInt(), StoryGlassDarkColors.primary.toArgb())
        assertEquals(0xFF14110F.toInt(), StoryGlassDarkColors.background.toArgb())
        assertEquals(0xFF7A4A00.toInt(), StoryGlassLightColors.primary.toArgb())
        assertEquals(0xFFFFF8F2.toInt(), StoryGlassLightColors.background.toArgb())
    }

    @Test fun `all fixed role foreground pairs satisfy normal text contrast`() {
        listOf(StoryGlassDarkColors, StoryGlassLightColors).forEach { scheme ->
            rolePairs(scheme).forEach { (foreground, background) ->
                assertTrue("contrast ${contrast(foreground, background)}", contrast(foreground, background) >= 4.5)
            }
            assertTrue(contrast(scheme.outline, scheme.surface) >= 3.0)
        }
    }

    @Test fun `reader icon and voice roles remain contrast safe in both schemes`() {
        listOf(StoryGlassDarkColors, StoryGlassLightColors).forEach { scheme ->
            assertTrue(contrast(scheme.onBackground, scheme.background) >= 4.5)
            assertTrue(contrast(scheme.primary, scheme.background) >= 3.0)
            assertTrue(contrast(scheme.onSecondaryContainer, scheme.secondaryContainer) >= 4.5)
            assertTrue(contrast(scheme.onSurfaceVariant, scheme.surfaceVariant) >= 4.5)
        }
    }

    private fun rolePairs(s: ColorScheme) = listOf(
        s.onPrimary to s.primary, s.onPrimaryContainer to s.primaryContainer,
        s.onSecondary to s.secondary, s.onSecondaryContainer to s.secondaryContainer,
        s.onTertiary to s.tertiary, s.onTertiaryContainer to s.tertiaryContainer,
        s.onBackground to s.background, s.onSurface to s.surface,
        s.onSurfaceVariant to s.surfaceVariant, s.onError to s.error
    )

    private fun contrast(a: Color, b: Color): Double {
        val l1 = luminance(a)
        val l2 = luminance(b)
        return (max(l1, l2) + .05) / (min(l1, l2) + .05)
    }

    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double = value.toDouble().let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
        return .2126 * channel(color.red) + .7152 * channel(color.green) + .0722 * channel(color.blue)
    }
}
