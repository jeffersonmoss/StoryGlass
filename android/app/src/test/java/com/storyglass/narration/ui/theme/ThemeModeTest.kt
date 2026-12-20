package com.storyglass.narration.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeModeTest {
    @Test fun `only dark and light are supported and invalid input fails dark`() {
        assertEquals(listOf(ThemeMode.DARK, ThemeMode.LIGHT), ThemeMode.entries)
        assertEquals(ThemeMode.DARK, ThemeMode.parse(null))
        assertEquals(ThemeMode.DARK, ThemeMode.parse("SYSTEM"))
        assertEquals(ThemeMode.DARK, ThemeMode.parse("light"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.parse("LIGHT"))
    }
}
