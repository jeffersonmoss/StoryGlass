package com.storyglass.narration.reader

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.click
import com.storyglass.narration.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic prose only; offsets are asserted against the canonical string, never found by text search. */
class GeneratedCanonicalLongPressGestureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private class Recorded {
        val narrate = mutableListOf<Int>()
        val copy = mutableListOf<Pair<Int, Int>>()
        val lookUp = mutableListOf<Pair<Int, Int>>()
        var askCalls = 0
    }

    private fun show(
        recorded: Recorded,
        followController: ReaderFollowController = ReaderFollowController(),
        textProvider: () -> String
    ) {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    CanonicalTextViewport(
                        canonicalText = textProvider(),
                        highlight = null,
                        currentOffset = 0,
                        playing = false,
                        textScalePercent = 100,
                        followController = followController,
                        recenterToken = 0,
                        foreground = true,
                        onPinch = { _, _, _ -> },
                        onDoubleTap = { recorded.askCalls++ },
                        onWordLongPress = recorded.narrate::add,
                        onCopySelection = { start, end -> recorded.copy += start to end },
                        onLookupSelection = { start, end -> recorded.lookUp += start to end }
                    )
                }
            }
        }
    }

    private fun menuShowing() = compose.onAllNodesWithTag(ReaderTextSelectionTags.MENU)
        .fetchSemanticsNodes().isNotEmpty()

    private fun longPress(text: String, atLeftEdge: Boolean = false) {
        compose.onNodeWithText(text).performTouchInput {
            down(if (atLeftEdge) centerLeft + Offset(8f, 0f) else center)
            advanceEventTime(800L)
            up()
        }
        compose.waitUntil(5_000L) { menuShowing() }
    }

    private fun dragHandle(tag: String, deltaX: Float, deltaY: Float) {
        compose.onNodeWithTag(tag).performTouchInput {
            swipe(center, center + Offset(deltaX, deltaY), 400L)
        }
        compose.waitForIdle()
    }

    private val firstParagraph = "Lanterns hung along the quiet harbor wall."
    private val secondParagraph = "Rain kept to the far hills, and the ferries slept."
    private val thirdParagraph = "Morning arrived slowly over the empty piers."
    private val threeParagraphs = "$firstParagraph\n\n$secondParagraph\n\n$thirdParagraph"

    @Test fun realLongPressSelectsInsteadOfNarratingThenNarrateUsesSelectionStart() {
        var text by mutableStateOf("Alpha beta gamma")
        val recorded = Recorded()
        val follow = ReaderFollowController()
        show(recorded, follow) { text }

        longPress("Alpha beta gamma")
        assertTrue("long press must not narrate", recorded.narrate.isEmpty())
        assertTrue("selecting suspends follow", follow.suspended)
        compose.onNodeWithTag(ReaderTextSelectionTags.START_HANDLE).assertExists()
        compose.onNodeWithTag(ReaderTextSelectionTags.END_HANDLE).assertExists()

        compose.onNodeWithTag(ReaderTextSelectionTags.NARRATE).performClick()
        compose.waitUntil(5_000L) { recorded.narrate.size == 1 }
        assertTrue(recorded.narrate.single() in text.indices)
        assertFalse("action clears the selection", menuShowing())

        compose.runOnUiThread { text = "Delta epsilon zeta" }
        longPress("Delta epsilon zeta")
        compose.onNodeWithTag(ReaderTextSelectionTags.NARRATE).performClick()
        compose.waitUntil(5_000L) { recorded.narrate.size == 2 }
        assertTrue(recorded.narrate.all { it in text.indices })
    }

    @Test fun copyAndLookUpReportExactCanonicalRangeNotFirstTextMatch() {
        val repeated = "Same quiet words here."
        val text = "$repeated\n\n$repeated"
        val secondStart = repeated.length + 2
        val recorded = Recorded()
        show(recorded) { text }

        // The second of two identical paragraphs: indexOf(selectedText) would answer the first.
        compose.onAllNodesWithText(repeated)[1].performTouchInput {
            down(center); advanceEventTime(800L); up()
        }
        compose.waitUntil(5_000L) { menuShowing() }
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { recorded.copy.size == 1 }
        val (start, end) = recorded.copy.single()
        assertTrue("range is in the second paragraph", start >= secondStart && end <= text.length)
        assertTrue(end > start)
        assertFalse(menuShowing())

        compose.onAllNodesWithText(repeated)[0].performTouchInput {
            down(center); advanceEventTime(800L); up()
        }
        compose.waitUntil(5_000L) { menuShowing() }
        compose.onNodeWithTag(ReaderTextSelectionTags.LOOK_UP).performClick()
        compose.waitUntil(5_000L) { recorded.lookUp.size == 1 }
        val (lookStart, lookEnd) = recorded.lookUp.single()
        assertTrue(lookStart >= 0 && lookEnd <= repeated.length && lookEnd > lookStart)
        assertTrue(recorded.narrate.isEmpty())
    }

    @Test fun endHandleExtendsSelectionAcrossParagraphs() {
        val recorded = Recorded()
        show(recorded) { threeParagraphs }
        longPress(firstParagraph, atLeftEdge = true)

        val from = compose.onNodeWithTag(ReaderTextSelectionTags.END_HANDLE)
            .fetchSemanticsNode().boundsInRoot.center
        val target = compose.onNodeWithText(thirdParagraph).fetchSemanticsNode().boundsInRoot.center
        dragHandle(ReaderTextSelectionTags.END_HANDLE, target.x - from.x, target.y - from.y)

        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { recorded.copy.size == 1 }
        val (start, end) = recorded.copy.single()
        assertEquals(0, start)
        assertTrue("end must cross into a later paragraph", end > firstParagraph.length + 2)
        assertTrue(end <= threeParagraphs.length)
    }

    @Test fun startHandleShrinksButNeverPassesTheEnd() {
        val recorded = Recorded()
        show(recorded) { threeParagraphs }
        longPress(firstParagraph, atLeftEdge = true)

        dragHandle(ReaderTextSelectionTags.END_HANDLE, 400f, 0f)
        dragHandle(ReaderTextSelectionTags.START_HANDLE, 1_000_000f, 0f)

        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { recorded.copy.size == 1 }
        val (start, end) = recorded.copy.single()
        assertTrue("start moved right", start > 0)
        assertTrue("range stays non-empty and inside the text", start < end && end <= threeParagraphs.length)
    }

    @Test fun tapOutsideMenuClearsSelectionWithoutCallbacks() {
        val recorded = Recorded()
        show(recorded) { threeParagraphs }
        longPress(secondParagraph)

        // The definition now covers the next paragraph. Tap above the
        // selection, outside the card, to exercise the dismissal gesture.
        compose.onNodeWithText(firstParagraph).performTouchInput { click(centerLeft + Offset(8f, 0f)) }
        compose.waitUntil(5_000L) { !menuShowing() }

        assertTrue(recorded.copy.isEmpty() && recorded.lookUp.isEmpty() && recorded.narrate.isEmpty())
    }

    @Test fun bookTextChangeClearsSelectionSoNoStaleActionRuns() {
        var text by mutableStateOf(threeParagraphs)
        val recorded = Recorded()
        show(recorded) { text }
        longPress(secondParagraph)

        compose.runOnUiThread { text = "A different synthetic book begins here." }
        compose.waitUntil(5_000L) { !menuShowing() }
        compose.onNodeWithTag(ReaderTextSelectionTags.START_HANDLE).assertDoesNotExist()
        assertTrue(recorded.copy.isEmpty() && recorded.narrate.isEmpty())
    }

    @Test fun realDoubleTapAsksAndLongPressOnlySelects() {
        val recorded = Recorded()
        show(recorded) { "Alpha beta gamma" }

        compose.onNodeWithText("Alpha beta gamma").performTouchInput {
            down(center); up(); advanceEventTime(100L); down(center); up()
        }
        compose.waitUntil(5_000L) { recorded.askCalls == 1 }
        longPress("Alpha beta gamma")
        compose.onNodeWithTag(ReaderTextSelectionTags.NARRATE).performClick()
        compose.waitUntil(5_000L) { recorded.narrate.size == 1 }

        assertEquals(1, recorded.askCalls)
        assertTrue(recorded.narrate.single() in "Alpha beta gamma".indices)
    }

    @Test fun selectionMathKeepsRangesWholeNonEmptyAndCapped() {
        val text = "ab😀cd" // "ab", one surrogate pair, "cd"
        val selection = ReaderTextSelection(0, 5)

        assertEquals(2, ReaderTextSelectionMath.snapToCodePoint(text, 3))
        assertEquals(4, ReaderTextSelectionMath.snapToCodePoint(text, 3, forward = true))
        assertEquals(ReaderTextSelection(0, 4), ReaderTextSelectionMath.withEnd(selection, 3, text))
        // Start may not cross the final code point, and the end may not cross the first.
        assertEquals(ReaderTextSelection(4, 5), ReaderTextSelectionMath.withStart(selection, 99, text))
        assertEquals(ReaderTextSelection(0, 1), ReaderTextSelectionMath.withEnd(selection, -5, text))
        assertEquals(ReaderTextSelection(0, 6), ReaderTextSelectionMath.withEnd(selection, 99, text))
        assertEquals(ReaderTextSelection(2, 4), ReaderTextSelectionMath.normalized(ReaderTextSelection(3, 4), text))

        assertEquals(0f, ReaderTextSelectionMath.safeCoordinate(Float.NaN), 0f)
        assertEquals(ReaderTextSelectionMath.MAX_COORDINATE_PX, ReaderTextSelectionMath.safeCoordinate(Float.POSITIVE_INFINITY), 0f)
        assertEquals(-ReaderTextSelectionMath.MAX_COORDINATE_PX, ReaderTextSelectionMath.safeCoordinate(-1e30f), 0f)

        assertEquals(0f, ReaderTextSelectionMath.edgeScrollStepPx(500f, 1_000f, 100f, 10f), 0f)
        assertTrue(ReaderTextSelectionMath.edgeScrollStepPx(0f, 1_000f, 100f, 10f) < 0f)
        assertTrue(ReaderTextSelectionMath.edgeScrollStepPx(1_000f, 1_000f, 100f, 10f) > 0f)
        assertEquals(0f, ReaderTextSelectionMath.edgeScrollStepPx(5f, 0f, 100f, 10f), 0f)

        val menu = ReaderTextSelectionMath.menuTopLeft(
            startTop = 300f, endBottom = 340f, anchorX = 2_000f,
            menuWidth = 200f, menuHeight = 48f, boxWidth = 600f, boxHeight = 1_000f,
            gap = 8f, handleReserve = 24f
        )
        assertEquals(600f - 200f - 8f, menu.x, 0f)
        assertEquals(300f - 8f - 48f, menu.y, 0f)
    }
}
