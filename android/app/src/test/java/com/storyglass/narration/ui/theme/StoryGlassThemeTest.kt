package com.storyglass.narration.ui.theme

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class StoryGlassThemeTest {
    @Test fun `real composition supplies exact background and foreground in both modes`() {
        listOf(
            ThemeMode.DARK to (StoryGlassDarkColors.background to StoryGlassDarkColors.onBackground),
            ThemeMode.LIGHT to (StoryGlassLightColors.background to StoryGlassLightColors.onBackground)
        ).forEach { (mode, expected) ->
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            var composed = false
            var background = Color.Unspecified
            var foreground = Color.Unspecified
            activity.setContent {
                StoryGlassTheme(mode) {
                    composed = true
                    background = MaterialTheme.colorScheme.background
                    foreground = LocalContentColor.current
                }
            }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(composed)
            assertEquals(expected.first, background)
            assertEquals(expected.second, foreground)
            assertTrue(activity.findViewById<android.view.ViewGroup>(android.R.id.content).childCount > 0)
            activity.finish()
        }
    }
}
