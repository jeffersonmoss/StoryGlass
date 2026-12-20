package com.storyglass.narration.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.storyglass.narration.importer.EditionPage
import com.storyglass.narration.importer.PageIndex
import com.storyglass.narration.createReaderComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReaderReadingHistoryControlsTest {
    @get:Rule val compose = createReaderComposeRule()

    @Test fun `displayed history locations jump on tap while session header still expands`() {
        val history = ReaderSessionHistory(
            stableId = "reading-history-session",
            startCanonicalOffset = 50,
            startedAtEpochMs = 1_759_700_000_000L,
            lastCanonicalOffset = 150,
            lastCheckpointAtEpochMs = 1_759_702_000_000L,
            endedAtEpochMs = 1_759_702_000_000L,
            furthestExploredCanonicalOffset = 320,
            narrationCanonicalOffset = 230
        )
        val pages = PageIndex(
            listOf(
                EditionPage(0, "1"), EditionPage(50, "2"), EditionPage(150, "3"),
                EditionPage(230, "4"), EditionPage(320, "5")
            ),
            estimated = false
        )
        var jumpTarget = -1
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ReaderSessionHistorySubpage(
                    sourceSessions = listOf(history),
                    sessionRows = ReaderHistoryPresentation.sessionRows(listOf(history), canonicalLength = 400),
                    pageIndex = pages,
                    onBack = {},
                    onDone = {},
                    onStartJump = { jumpTarget = it },
                    onCheckpointJump = { jumpTarget = it }
                )
            }
        }

        compose.onNodeWithText("p. 5").assertIsDisplayed().performClick()
        assertEquals(320, jumpTarget)
        compose.onNodeWithText("Narration ended").assertDoesNotExist()
        compose.onNodeWithTag("history-session-reading-history-session-start").performClick()
        assertEquals(50, jumpTarget)
        compose.onNodeWithTag("history-session-reading-history-session-checkpoint").performClick()
        assertEquals(150, jumpTarget)
        compose.onNodeWithTag("history-session-reading-history-session-row").performClick()
        assertEquals(150, jumpTarget)
        compose.onNodeWithText("Narration ended").assertIsDisplayed()
        compose.onNodeWithText("p. 4").performClick()
        assertEquals(230, jumpTarget)
    }

    @Test fun `dismiss X hides both detached narration controls`() {
        var dismissCalls = 0
        val hidden = mutableStateOf(false)
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize()) {
                    ReturnToNarrationControl(
                        visible = true,
                        hidden = hidden.value,
                        onHiddenChange = { hidden.value = it },
                        onReturnToPlayback = {},
                        onDismissNarrationPosition = { dismissCalls++ }
                    )
                }
            }
        }

        compose.onNodeWithText("Back to playback").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause narration and keep reading here").performClick()
        compose.onNodeWithText("Back to playback").assertDoesNotExist()
        compose.onNodeWithContentDescription("Return to playback control hidden").assertIsDisplayed()
        assertEquals(1, dismissCalls)
    }

    @Test fun `scrollbar taps do not navigate and dragging scrubs whole book`() {
        var startedAt = -1
        var finishedAt = -1
        val updates = mutableListOf<Int>()
        val scrollPosition = mutableStateOf(0 to 0)
        val scrollbarEnabled = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(width = 48.dp, height = 300.dp)) {
                    ReaderBookScrollbar(
                        canonicalLength = 10_000,
                        visibleOffset = 1_000,
                        scrollPosition = scrollPosition.value,
                        enabled = scrollbarEnabled.value,
                        visibleSpan = 500,
                        onScrubStart = { startedAt = it },
                        onScrub = { updates += it },
                        onScrubFinished = { finishedAt = it },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        compose.runOnIdle {
            scrollPosition.value = 0 to 1
            scrollbarEnabled.value = true
        }
        compose.waitForIdle()

        compose.onNodeWithTag("reader-book-scrollbar").performTouchInput {
            val centerX = width * 0.9f
            click(Offset(centerX, height * 0.92f))
            val thumbHeight = height * (48f / 300f)
            val thumbCenter = height * 0.10f * (1f - 48f / 300f) + thumbHeight / 2f
            click(Offset(centerX, thumbCenter))
            // The old, inboard grab strip must no longer catch text-adjacent drags.
            down(Offset(width * 0.5f, thumbCenter))
            moveTo(Offset(width * 0.5f, height * 0.99f))
            up()
        }
        compose.runOnIdle {
            assertEquals(-1, startedAt)
            assertEquals(-1, finishedAt)
            assertTrue("tap should not navigate", updates.isEmpty())
        }

        compose.onNodeWithTag("reader-book-scrollbar").performTouchInput {
            val centerX = width * 0.9f
            val thumbHeight = height * (48f / 300f)
            val thumbCenter = height * 0.10f * (1f - 48f / 300f) + thumbHeight / 2f
            down(Offset(centerX, thumbCenter))
            moveTo(Offset(centerX, height * 0.99f))
            up()
        }
        compose.runOnIdle {
            assertEquals(1_000, startedAt)
            assertTrue("drag should move near the end of the book", (updates.maxOrNull() ?: 0) >= 8_500)
            assertEquals(10_000, finishedAt)
        }
    }
}
