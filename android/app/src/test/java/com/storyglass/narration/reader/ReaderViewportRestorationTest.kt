package com.storyglass.narration.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import com.storyglass.narration.createReaderComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReaderViewportRestorationTest {
    @get:Rule val compose = createReaderComposeRule()
    private val text = (0 until 120).joinToString("\n\n") { index ->
        "Paragraph $index. " + "Generated reading words remain at the same visible location. ".repeat(12)
    }
    private val all = CanonicalParagraphs.from(text)
    private var shown by mutableStateOf(true)
    private var foreground by mutableStateOf(true)
    private var scale by mutableStateOf(100)
    private var width by mutableStateOf(360)
    private var offset by mutableStateOf(all[70].start + 150)
    private var recenter by mutableStateOf(0)
    private var prepared by mutableStateOf(all)
    private var initial: ReaderViewportAnchor? = null
    private var captured: ReaderViewportAnchor? = null
    private var follow = ReaderFollowController()
    private var upgradeDuringStartup = false
    private val positions = mutableListOf<Int>()

    private fun mount() {
        compose.setContent {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (upgradeDuringStartup) {
                    repeat(2) { androidx.compose.runtime.withFrameNanos { } }
                    prepared = all
                }
            }
            MaterialTheme {
                if (shown) Box(Modifier.size(width.dp, 640.dp)) {
                    CanonicalTextViewport(
                        canonicalText = text, highlight = null, currentOffset = offset,
                        playing = false, textScalePercent = scale, followController = follow,
                        recenterToken = recenter, foreground = foreground,
                        onPinch = { _, _, _ -> }, onDoubleTap = {}, onWordLongPress = {},
                        onManualReadingPosition = { positions += it },
                        preparedParagraphs = prepared, initialViewportAnchor = initial,
                        onViewportAnchorChange = { captured = it }
                    )
                }
            }
        }
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
    }
    private fun anchor(): ReaderViewportAnchor = requireNotNull(captured)
    private fun assertSameScreen(expected: ReaderViewportAnchor, actual: ReaderViewportAnchor) {
        assertEquals(expected.paragraphStart, actual.paragraphStart)
        assertEquals(expected.paragraphScrollOffsetPx, actual.paragraphScrollOffsetPx)
        assertEquals(expected.visibleCanonicalOffset, actual.visibleCanonicalOffset)
    }

    @Test fun `fast startup window replacement preserves canonical reading location`() {
        prepared = ReaderInitialWindowBuilder.around(text, offset).paragraphs
        upgradeDuringStartup = true
        follow.onUserScroll(false)
        mount()
        assertTrue("Must not reuse the small window index in the full book: $captured",
            anchor().visibleCanonicalOffset > all[65].start)
        assertTrue(positions.isEmpty())
    }

    @Test fun `brief app switch keeps manually scrolled screen without new position writes`() {
        mount()
        val original = anchor()
        compose.onNodeWithTag("canonical-viewport").performTouchInput { swipeUp() }
        settle()
        assertTrue("Swipe $original -> $captured; positions=$positions", follow.suspended)
        val before = anchor()
        val writes = positions.toList()
        compose.runOnIdle { foreground = false }
        settle()
        compose.runOnIdle { foreground = true }
        settle()
        assertSameScreen(before, anchor())
        assertEquals(writes, positions)
    }

    @Test fun `fresh reader and preference store restore exact screen independently of narration`() {
        mount()
        compose.onNodeWithTag("canonical-viewport").performTouchInput { swipeUp() }
        settle()
        val before = anchor()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        ReaderViewportStore(context).save("generated-viewport", text.length, before)
        val writes = positions.toList()
        compose.runOnIdle { shown = false }
        settle()
        compose.runOnIdle {
            initial = ReaderViewportStore(context).load("generated-viewport", text.length)
            offset = 0
            prepared = ReaderInitialWindowBuilder.around(text, initial!!.visibleCanonicalOffset).paragraphs
            follow = ReaderFollowController().also { it.onUserScroll(false) }
            captured = null
            shown = true
        }
        settle()
        assertSameScreen(before, anchor())
        compose.runOnIdle { prepared = all }
        settle()
        assertSameScreen(before, anchor())
        assertEquals(writes, positions)
    }

    @Test fun `font reflow keeps the visible canonical line and does not record navigation`() {
        mount()
        compose.onNodeWithTag("canonical-viewport").performTouchInput { swipeUp() }
        settle()
        val before = anchor()
        val writes = positions.toList()
        compose.runOnIdle { scale = 130 }
        settle()
        val after = anchor()
        assertTrue("Old first line must still be visible after rewrap: $before -> $after",
            after.visibleCanonicalOffset <= before.visibleCanonicalOffset &&
                before.visibleCanonicalOffset - after.visibleCanonicalOffset < 100)
        assertEquals(writes, positions)
    }

    @Test fun `width change restores the visible line instead of the paused narration offset`() {
        mount()
        compose.onNodeWithTag("canonical-viewport").performTouchInput { swipeUp() }
        settle()
        val before = anchor()
        val writes = positions.toList()
        compose.runOnIdle { width = 280 }
        settle()
        val after = anchor()
        assertTrue(after.visibleCanonicalOffset <= before.visibleCanonicalOffset &&
            before.visibleCanonicalOffset - after.visibleCanonicalOffset < 100)
        assertEquals(writes, positions)
    }

    @Test fun `explicit navigation replaces a restored screen`() {
        mount()
        val before = anchor()
        compose.runOnIdle {
            offset = all[95].start + 100
            recenter++
        }
        settle()
        assertTrue(anchor().visibleCanonicalOffset > before.visibleCanonicalOffset)
        assertTrue(positions.isEmpty())
    }

    @Test fun `anchor scans next paragraph text when first visible item shows only bottom padding`() {
        val firstText = "First short paragraph."
        val nextText = "Next paragraph provides the visible line."
        val fillerText = "A third filler paragraph ensures the requested scroll can be reached."
        val canonicalText = "$firstText\n\n$nextText\n\n$fillerText"
        val paragraphs = CanonicalParagraphs.from(canonicalText)
        var captured by mutableStateOf<ReaderViewportAnchor?>(null)
        var firstVisibleIndex by mutableStateOf(-1)
        var firstScrollOffsetPx by mutableStateOf(-1)
        var requestedScrollOffsetPx by mutableStateOf(-1)
        var firstItemTextIntersects by mutableStateOf(true)
        var nextItemTextIntersects by mutableStateOf(false)

        compose.setContent {
            MaterialTheme {
                val listState = rememberLazyListState()
                val layouts = remember { mutableStateMapOf<Int, TextLayoutResult>() }
                val density = LocalDensity.current
                val viewportWidthPx = with(density) { 320.dp.roundToPx() }
                LaunchedEffect(listState) {
                    withFrameNanos { }
                    requestedScrollOffsetPx = with(density) { 60.dp.roundToPx() }
                    listState.scrollToItem(0, requestedScrollOffsetPx)
                    withFrameNanos { }
                    firstVisibleIndex = listState.firstVisibleItemIndex
                    firstScrollOffsetPx = listState.firstVisibleItemScrollOffset
                    val layoutInfo = listState.layoutInfo
                    val firstItem = layoutInfo.visibleItemsInfo.first { it.index == 0 }
                    val nextItem = layoutInfo.visibleItemsInfo.first { it.index == 1 }
                    firstItemTextIntersects = CanonicalViewportMath.firstVisibleLineOffset(
                        layouts.getValue(paragraphs[0].start), firstItem.offset,
                        layoutInfo.viewportStartOffset, layoutInfo.viewportEndOffset
                    ) != null
                    nextItemTextIntersects = CanonicalViewportMath.firstVisibleLineOffset(
                        layouts.getValue(paragraphs[1].start), nextItem.offset,
                        layoutInfo.viewportStartOffset, layoutInfo.viewportEndOffset
                    ) != null
                    captured = viewportAnchor(
                        paragraphs = paragraphs,
                        layouts = layouts,
                        listState = listState,
                        viewportWidthPx = viewportWidthPx,
                        textScalePercent = 100,
                        density = density.density,
                        fontScale = density.fontScale,
                        followSuspended = false
                    )
                }
                Box(Modifier.size(320.dp, 180.dp)) {
                    LazyColumn(state = listState) {
                        itemsIndexed(paragraphs, key = { _, paragraph -> paragraph.start }) { _, paragraph ->
                            Text(
                                text = paragraph.text,
                                onTextLayout = { layouts[paragraph.start] = it },
                                modifier = Modifier.padding(bottom = 80.dp)
                            )
                        }
                    }
                }
            }
        }

        compose.waitUntil(5_000L) { captured != null }
        val anchor = requireNotNull(captured)
        assertEquals("first item remains the restoration anchor", 0, firstVisibleIndex)
        assertEquals(requestedScrollOffsetPx, firstScrollOffsetPx)
        assertFalse("first item's bottom padding is visible, not its text", firstItemTextIntersects)
        assertTrue("next item's text is visible", nextItemTextIntersects)
        assertEquals(paragraphs.first().start, anchor.paragraphStart)
        assertEquals(firstScrollOffsetPx, anchor.paragraphScrollOffsetPx)
        assertEquals(paragraphs[1].start, anchor.visibleCanonicalOffset)
        assertTrue("the next paragraph's visible line is below the viewport top", anchor.visibleLineTopPx > 0f)
    }
}
