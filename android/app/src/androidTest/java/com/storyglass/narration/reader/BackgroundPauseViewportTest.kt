package com.storyglass.narration.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.storyglass.narration.core.WordRange
import com.storyglass.narration.ui.theme.StoryGlassTheme
import com.storyglass.narration.ui.theme.ThemeMode
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BackgroundPauseViewportTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scrollReturnsToThePausedWord() = checkReturn(false)
    @Test fun pagesReturnToThePausedWord() = checkReturn(true)

    @Test fun latePausedHighlightRestoresTheWordBeforeAPageBreakButRespectsManualReading() {
        val text = "We sail west. " + "Another line. ".repeat(200) + "Last word."
        val start = text.indexOf("sail")
        val end = start + "sail".length
        val highlight = mutableStateOf<WordRange?>(null)
        val follow = ReaderFollowController()
        compose.setContent {
            StoryGlassTheme(ThemeMode.LIGHT) {
                Box(Modifier.size(305.dp, 360.dp)) {
                    CanonicalTextViewport(
                        canonicalText = text, highlight = highlight.value, currentOffset = end,
                        playing = false, textScalePercent = 100, followController = follow,
                        foreground = true, recenterToken = 0, paged = true,
                        onPinch = { _, _, _ -> }, onDoubleTap = {}, onWordLongPress = {}
                    )
                }
            }
        }
        // On a cold start the character offset arrives before the audio word range.
        compose.onNodeWithText("west.", substring = true).assertIsDisplayed()
        compose.runOnIdle { highlight.value = WordRange(start, end) }
        compose.onNodeWithText("sail west.", substring = true).assertIsDisplayed()

        compose.runOnIdle {
            follow.onUserScroll()
            highlight.value = WordRange(text.indexOf("Last"), text.indexOf("Last") + 4)
        }
        compose.onNodeWithText("sail west.", substring = true).assertIsDisplayed()
    }

    @Test fun shortParagraphsKeepThePausedLineNearTheBottomAfterDistantJumps() {
        val body = (0..350).joinToString("\n\n") { "Line $it." }
        val offset = mutableIntStateOf(0)
        val token = mutableIntStateOf(0)
        val follow = ReaderFollowController()
        var firstVisible = -1
        compose.setContent {
            StoryGlassTheme(ThemeMode.LIGHT) {
                Box(Modifier.size(300.dp, 630.dp)) {
                    CanonicalTextViewport(
                        canonicalText = body, highlight = null, currentOffset = offset.intValue,
                        playing = false, textScalePercent = 60, followController = follow,
                        foreground = true, recenterToken = token.intValue,
                        onPinch = { _, _, _ -> }, onDoubleTap = {}, onWordLongPress = {},
                        onViewportPosition = { firstVisible = it }
                    )
                }
            }
        }
        for (number in listOf(220, 48, 280)) {
            val label = "Line $number."
            val target = body.indexOf(label)
            compose.runOnIdle {
                offset.intValue = target
                token.intValue++
            }
            compose.waitForIdle()
            val view = compose.onNodeWithTag("canonical-viewport").fetchSemanticsNode().boundsInRoot
            val line = compose.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val fraction = (line.center.y - view.top) / view.height
            assertTrue("Paused line at $fraction", fraction in 0.64f..0.86f)
            assertTrue("Stored top line $firstVisible should precede $target", firstVisible in 0 until target)
        }
    }

    private fun checkReturn(paged: Boolean) {
        val body = (0..240).joinToString("\n\n") { "Checkpoint $it. Another line." }
        val foreground = mutableStateOf(true)
        val offset = mutableIntStateOf(0)
        val token = mutableIntStateOf(0)
        val follow = ReaderFollowController()
        val restore = ReaderBackgroundResume()
        compose.setContent {
            StoryGlassTheme(ThemeMode.LIGHT) {
                Box(Modifier.size(305.dp, 360.dp)) {
                    CanonicalTextViewport(
                        canonicalText = body, highlight = null, currentOffset = offset.intValue,
                        playing = false, textScalePercent = 100, followController = follow,
                        foreground = foreground.value, recenterToken = token.intValue,
                        onPinch = { _, _, _ -> }, onDoubleTap = {}, onWordLongPress = {}, paged = paged
                    )
                }
            }
        }
        compose.onNodeWithText("Checkpoint 0.", substring = true).assertIsDisplayed()
        for (number in listOf(180, 63)) {
            val label = "Checkpoint $number."
            val departure = offset.intValue
            compose.runOnIdle {
                restore.leave(departure, departure, false)
                foreground.value = false
            }
            compose.runOnIdle {
                foreground.value = true
                // The database hasn't delivered the pause yet.
                assertNull(restore.observe(true, departure, departure, false))
            }
            compose.runOnIdle {
                val paused = body.indexOf(label)
                offset.intValue = requireNotNull(restore.observe(true, paused, paused, false))
                follow.recenter()
                token.intValue++
            }
            compose.waitForIdle()
            compose.onNodeWithText(label, substring = true).assertIsDisplayed()
        }
    }
}
