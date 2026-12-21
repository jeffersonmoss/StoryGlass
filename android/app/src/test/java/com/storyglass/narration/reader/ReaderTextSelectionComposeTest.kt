package com.storyglass.narration.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import com.storyglass.narration.createReaderComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ReaderTextSelectionComposeTest {
    @get:Rule val compose = createReaderComposeRule()

    private val repeatedParagraph = "Lamps crossed the moonlit harbor."
    private val repeatedBook = "$repeatedParagraph\n\n$repeatedParagraph"
    private val secondParagraphStart = repeatedParagraph.length + 2
    private val harborStartInParagraph = 26
    private val harborLength = 6

    private val narrated = mutableListOf<Int>()
    private val copied = mutableListOf<Pair<Int, Int>>()
    private val lookedUp = mutableListOf<Pair<Int, Int>>()
    private var askCalls = 0
    private var canonicalText by mutableStateOf(repeatedBook)
    private var copyCallback by mutableStateOf<(Int, Int) -> Unit>({ start, end -> copied += start to end })
    private var lookupCallback by mutableStateOf<(Int, Int) -> Unit>({ start, end -> lookedUp += start to end })
    private var narrateCallback by mutableStateOf<(Int) -> Unit>({ narrated += it })
    private val followController = ReaderFollowController()

    private fun mount(textProvider: () -> String = { canonicalText }) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 640.dp)) {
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
                        onDoubleTap = { askCalls++ },
                        onWordLongPress = { offset -> narrateCallback(offset) },
                        onCopySelection = { start, end -> copyCallback(start, end) },
                        onLookupSelection = { start, end -> lookupCallback(start, end) }
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    // Copy is an icon-only action now, so look for the action strip itself rather than its old text label.
    private fun menuShowing(): Boolean =
        compose.onAllNodesWithTag(ReaderTextSelectionTags.MENU).fetchSemanticsNodes().isNotEmpty()

    private fun paragraphNode(text: String, occurrence: Int) = compose.onAllNodesWithText(text)[occurrence]

    private fun localTextPoint(
        occurrence: Int,
        charOffset: Int,
        text: String = repeatedParagraph,
        horizontalFraction: Float = 0.5f
    ): Pair<androidx.compose.ui.test.SemanticsNodeInteraction, Offset> {
        val node = paragraphNode(text, occurrence)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val box = layouts.single().getBoundingBox(charOffset)
        val x = box.left + (box.right - box.left) * horizontalFraction
        return node to Offset(x, (box.top + box.bottom) / 2f)
    }

    private fun longPressWord(occurrence: Int, charOffset: Int, text: String = repeatedParagraph) {
        val (node, point) = localTextPoint(occurrence, charOffset, text)
        node.performTouchInput {
            down(point)
            advanceEventTime(800L)
            up()
        }
        compose.waitUntil(5_000L) { menuShowing() }
    }

    private fun dragHandleTo(tag: String, target: Offset) {
        val selected = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes().mapNotNull { node ->
                val range = node.config.getOrNull(SemanticsProperties.TextSelectionRange)
                    ?: return@mapNotNull null
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                Triple(node, layouts.single(), range)
            }.sortedBy { it.first.boundsInRoot.top }
        val isStart = tag == ReaderTextSelectionTags.START_HANDLE
        val (node, layout, range) = if (isStart) selected.first() else selected.last()
        val rect = if (isStart) layout.getCursorRect(range.start)
            else layout.getBoundingBox(layout.layoutInput.text.text.offsetByCodePoints(range.end, -1))
        val anchor = node.boundsInRoot.topLeft + Offset(
            if (isStart) rect.left else rect.right, (rect.top + rect.bottom) / 2f
        )
        compose.onNodeWithTag(tag).performTouchInput {
            // Finger stays below/outside the text caret by its original grab offset.
            swipe(center, center + (target - anchor), 400L)
        }
        // Releasing the handle starts a fresh dictionary lookup off the UI thread.
        compose.waitUntil(5_000L) { menuShowing() }
    }

    @Test fun `long press shows handles without narration and Narrate uses selected canonical start`() {
        mount()
        longPressWord(occurrence = 1, charOffset = harborStartInParagraph + 2)

        compose.onNodeWithTag(ReaderTextSelectionTags.MENU).assertExists()
        compose.onNodeWithTag(ReaderTextSelectionTags.START_HANDLE).assertExists()
        compose.onNodeWithTag(ReaderTextSelectionTags.END_HANDLE).assertExists()
        assertTrue("long press selects without narrating", narrated.isEmpty())

        compose.onNodeWithTag(ReaderTextSelectionTags.NARRATE).performClick()
        compose.waitUntil(5_000L) { narrated.size == 1 }
        assertEquals(listOf(secondParagraphStart + harborStartInParagraph), narrated)
        assertFalse(menuShowing())
    }

    @Test fun `Copy and Look Up report exact canonical range in the later repeated paragraph`() {
        mount()
        val start = secondParagraphStart + harborStartInParagraph
        val expected = start to start + harborLength

        longPressWord(occurrence = 1, charOffset = harborStartInParagraph + 2)
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { copied.size == 1 }
        assertEquals(listOf(expected), copied)

        longPressWord(occurrence = 1, charOffset = harborStartInParagraph + 2)
        compose.onNodeWithTag(ReaderTextSelectionTags.LOOK_UP).performClick()
        compose.waitUntil(5_000L) { lookedUp.size == 1 }
        assertEquals(listOf(expected), lookedUp)
        assertTrue(narrated.isEmpty())
    }

    @Test fun `dragging end handle expands selection into later canonical paragraph`() {
        mount()
        longPressWord(occurrence = 0, charOffset = 1)
        val target = localTextPoint(occurrence = 1, charOffset = harborStartInParagraph + 2)
        val targetGlobal = target.first.fetchSemanticsNode().boundsInRoot.topLeft + target.second

        dragHandleTo(ReaderTextSelectionTags.END_HANDLE, targetGlobal)
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { copied.size == 1 }

        val (start, end) = copied.single()
        assertEquals(0, start)
        assertTrue("selection extends into the second paragraph", end > secondParagraphStart)
        assertTrue(end <= repeatedBook.length)
    }

    @Test fun `recomposition uses current callback and text replacement clears stale selection`() {
        mount()
        val start = secondParagraphStart + harborStartInParagraph
        val currentCopies = mutableListOf<Pair<Int, Int>>()
        longPressWord(occurrence = 1, charOffset = harborStartInParagraph + 2)
        compose.runOnIdle { copyCallback = { from, to -> currentCopies += from to to } }
        compose.waitForIdle()
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { currentCopies.size == 1 }
        assertEquals(listOf(start to start + harborLength), currentCopies)
        assertTrue("obsolete callback was replaced", copied.isEmpty())

        longPressWord(occurrence = 0, charOffset = 1)
        compose.runOnIdle { canonicalText = "A different synthetic page replaces the old selection." }
        compose.waitUntil(5_000L) { !menuShowing() }
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).assertDoesNotExist()
        assertEquals(1, currentCopies.size)
        assertTrue(narrated.isEmpty())

        compose.runOnIdle { canonicalText = "$repeatedParagraph\n\nA replacement second paragraph." }
        longPressWord(occurrence = 0, charOffset = harborStartInParagraph + 2)
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { currentCopies.size == 2 }
        assertEquals(harborStartInParagraph to harborStartInParagraph + harborLength, currentCopies.last())
    }

    @Test fun `double tap still invokes Ask`() {
        mount()
        val (node, point) = localTextPoint(occurrence = 0, charOffset = 2)

        node.performTouchInput {
            down(point)
            up()
            advanceEventTime(100L)
            down(point)
            up()
        }
        compose.waitUntil(5_000L) { askCalls == 1 }
        assertEquals(1, askCalls)
        assertTrue(narrated.isEmpty())
    }

    @Test fun `both handles remain draggable around a one letter selection after expansion`() {
        val shortWordText = "Wait. I can continue reading."
        canonicalText = shortWordText
        mount()
        longPressWord(occurrence = 0, charOffset = 6, text = shortWordText)

        val laterWord = localTextPoint(occurrence = 0, charOffset = 23, text = shortWordText)
        val laterWordGlobal = laterWord.first.fetchSemanticsNode().boundsInRoot.topLeft + laterWord.second
        dragHandleTo(ReaderTextSelectionTags.END_HANDLE, laterWordGlobal)

        val waitPoint = localTextPoint(occurrence = 0, charOffset = 2, text = shortWordText)
        val waitGlobal = waitPoint.first.fetchSemanticsNode().boundsInRoot.topLeft + waitPoint.second
        dragHandleTo(ReaderTextSelectionTags.START_HANDLE, waitGlobal)

        val iLeft = localTextPoint(occurrence = 0, charOffset = 6, text = shortWordText, horizontalFraction = 0.1f)
        val iLeftGlobal = iLeft.first.fetchSemanticsNode().boundsInRoot.topLeft + iLeft.second
        dragHandleTo(ReaderTextSelectionTags.START_HANDLE, iLeftGlobal)

        val iRight = localTextPoint(occurrence = 0, charOffset = 6, text = shortWordText, horizontalFraction = 0.9f)
        val iRightGlobal = iRight.first.fetchSemanticsNode().boundsInRoot.topLeft + iRight.second
        dragHandleTo(ReaderTextSelectionTags.END_HANDLE, iRightGlobal)
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY).performClick()
        compose.waitUntil(5_000L) { copied.size == 1 }

        assertEquals(6 to 7, copied.single())
        assertEquals("I", shortWordText.substring(copied.single().first, copied.single().second))
    }

    @Test fun `selection shows a separate definition group and three named icon actions`() {
        mount()
        longPressWord(occurrence = 1, charOffset = harborStartInParagraph + 2)

        compose.onNodeWithTag(ReaderTextSelectionTags.NARRATE)
            .assertContentDescriptionEquals("Play the book from here").assertIsEnabled()
        compose.onNodeWithTag(ReaderTextSelectionTags.LOOK_UP)
            .assertContentDescriptionEquals("Search selected words online").assertIsEnabled()
        compose.onNodeWithTag(ReaderTextSelectionTags.COPY)
            .assertContentDescriptionEquals("Copy").assertIsEnabled()
        // A single word always gets a card: its entry, "No entry", or "Offline dictionary unavailable"
        // when no dictionary asset is present in this unit test.
        compose.onNodeWithTag("reader-definition").assertExists()
        compose.onNodeWithTag("reader-selection-wikipedia").assertExists()
        val menu = compose.onNodeWithTag(ReaderTextSelectionTags.MENU).fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("reader-definition").fetchSemanticsNode().boundsInRoot
        assertFalse("definition and actions are separate surfaces", menu.overlaps(card))
    }
}
