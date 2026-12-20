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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.storyglass.narration.importer.EditionPage
import com.storyglass.narration.importer.PageIndex
import com.storyglass.narration.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Compose-only control coverage; no library, playback service, or persisted book fixture is used. */
class ReadingHistoryControlsDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun readingHistoryLocationsNavigateOnTapAndHeaderStillExpands() {
        val session = ReaderSessionHistory(
            stableId = "controls-session",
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
                    sourceSessions = listOf(session),
                    sessionRows = ReaderHistoryPresentation.sessionRows(listOf(session), canonicalLength = 400),
                    pageIndex = pages,
                    onBack = {},
                    onDone = {},
                    onStartJump = { jumpTarget = it },
                    onCheckpointJump = { jumpTarget = it }
                )
            }
        }

        compose.onNodeWithText("p. 5").assertIsDisplayed()
        compose.onNodeWithText("p. 5").performClick()
        compose.runOnIdle { assertEquals(320, jumpTarget) }
        compose.onNodeWithText("Narration ended").assertDoesNotExist()
        compose.onNodeWithTag("history-session-controls-session-start").performClick()
        compose.runOnIdle { assertEquals(50, jumpTarget) }
        compose.onNodeWithTag("history-session-controls-session-checkpoint").performClick()
        compose.runOnIdle { assertEquals(150, jumpTarget) }
        compose.onNodeWithTag("history-session-controls-session-row").performClick()
        compose.onNodeWithText("Narration ended").assertIsDisplayed()
        compose.onNodeWithText("p. 4").performClick()
        compose.runOnIdle { assertEquals(230, jumpTarget) }
    }

    @Test fun dismissXHidesBothDetachedControls() {
        val hidden = mutableStateOf(false)
        var dismissCalls = 0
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
        compose.runOnIdle { assertEquals(1, dismissCalls) }
    }

    @Test fun locationArrowsInvokeTheirIndependentCallbacks() {
        var backCalls = 0
        var forwardCalls = 0
        compose.setContent {
            MaterialTheme {
                ReaderChrome(
                    readerTitle = "Chapter", bookTitle = "Fixture", playing = false,
                    bookmarked = false, followSuspended = false, progressLabel = "p. 1",
                    progressContentDescription = "Reading position", onProgressDisplayTap = {},
                    textScalePercent = 100, onPreviousSentence = {}, onPlayPause = {},
                    onBackToPlayback = {}, onBookmark = {}, onAsk = {}, onScaleDown = {},
                    onScaleUp = {}, onScaleReset = {}, installedVoices = emptyList(),
                    selectedVoice = null, voiceMessage = "", onPreviewVoice = {}, onSelectVoice = {},
                    narrationSource = ReaderNarrationSource.ANDROID_VOICE,
                    androidNarratorAvailable = true, audiobookAvailable = false,
                    narrationSourceSwitching = false, narrationSourceMessage = null, onNarrationSource = {},
                    onPreviousWord = {}, onNextWord = {}, canonicalText = "A small fixture.", currentOffset = 0,
                    pageIndex = PageIndex(listOf(EditionPage(0, "1")), estimated = false), onLocationJump = {},
                    themeMode = ThemeMode.DARK, themeSaving = false, themeError = null,
                    onThemeMode = {}, onClearThemeError = {}, speedContent = {}, bookmarks = emptyList(),
                    sessions = emptyList(), onBookmarkHistoryJump = {}, onSessionStartJump = {},
                    onSessionCheckpointJump = {}, onSettings = {}, onHowToUse = {}, onActionsOpen = {},
                    canNavigateBack = true, canNavigateForward = true,
                    onNavigateBack = { backCalls++ }, onNavigateForward = { forwardCalls++ }
                ) { androidx.compose.material3.Text("Fixture reading text") }
            }
        }

        compose.onNodeWithContentDescription("Back to previous location").performClick()
        compose.onNodeWithContentDescription("Forward to next location").performClick()
        compose.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(1, forwardCalls)
        }
    }

    @Test fun scrollbarThumbDragReportsTheWholeBookOffsetAndVisibilityTracksMotion() {
        var startedAt = -1
        var finishedAt = -1
        val updates = mutableListOf<Int>()
        val scrollPosition = mutableStateOf(0 to 0)
        val scrollbarEnabled = mutableStateOf(false)
        // Allow one frame for the scroll effect and a second for the visibility change.
        compose.mainClock.autoAdvance = false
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

        compose.onNodeWithContentDescription("Book position scrollbar").assertDoesNotExist()
        compose.runOnIdle {
            scrollPosition.value = 0 to 1
            scrollbarEnabled.value = true
        }
        compose.mainClock.advanceTimeBy(64L)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Book position scrollbar").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()
        compose.runOnIdle { scrollPosition.value = 0 to 2 }
        compose.mainClock.advanceTimeBy(64L)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Book position scrollbar").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_072L)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Book position scrollbar").assertDoesNotExist()
        compose.runOnIdle { scrollPosition.value = 0 to 3 }
        compose.mainClock.advanceTimeBy(64L)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Book position scrollbar").assertIsDisplayed()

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
            assertTrue("drag should map near the end of the book", (updates.maxOrNull() ?: 0) >= 8_500)
            assertEquals(10_000, finishedAt)
        }
    }

    @Test fun scrollbarIgnoresTapsAndTrackDragsButRespondsToThumbDrags() {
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
            val minimumThumb = height * (48f / 300f)
            val thumbCenter = (height - minimumThumb) * 0.10f + minimumThumb / 2f
            click(Offset(centerX, thumbCenter))
        }
        compose.runOnIdle {
            assertEquals(-1, startedAt)
            assertEquals(-1, finishedAt)
            assertTrue("tap should not navigate", updates.isEmpty())
        }

        compose.onNodeWithTag("reader-book-scrollbar").performTouchInput {
            val centerX = width * 0.9f
            down(Offset(centerX, height * 0.80f))
            moveTo(Offset(centerX, height * 0.99f))
            up()
        }
        compose.runOnIdle {
            assertEquals(-1, startedAt)
            assertEquals(-1, finishedAt)
            assertTrue("dragging the empty track should not navigate", updates.isEmpty())
        }
        compose.onNodeWithTag("reader-book-scrollbar").performTouchInput {
            val centerX = width * 0.9f
            val thumbHeight = height * (48f / 300f)
            val thumbCenter = (height - thumbHeight) * 0.10f + thumbHeight / 2f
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
