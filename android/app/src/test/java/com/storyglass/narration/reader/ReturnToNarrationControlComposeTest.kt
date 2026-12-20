package com.storyglass.narration.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import com.storyglass.narration.createReaderComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReturnToNarrationControlComposeTest {
    @get:Rule val compose = createReaderComposeRule()

    @Test fun `right swipe hides and left swipe in the same zone restores the pill`() {
        var hidden by mutableStateOf(false)
        var returned = 0
        compose.setContent {
            MaterialTheme {
                ReturnToNarrationControl(
                    visible = true,
                    hidden = hidden,
                    onHiddenChange = { hidden = it },
                    onReturnToPlayback = { returned++ },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        compose.onNodeWithText("Back to playback").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertTrue(hidden)
        compose.onNodeWithContentDescription("Return to playback control hidden")
            .assertIsDisplayed()
            .performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText("Back to playback").assertIsDisplayed()
        assertEquals(0, returned)
    }

    @Test fun `hidden zone leaves ordinary taps and vertical underlay interaction alone`() {
        var hidden by mutableStateOf(true)
        var underlayTaps by mutableIntStateOf(0)
        lateinit var lazyState: LazyListState
        compose.setContent {
            MaterialTheme {
                val rememberedLazyState = rememberLazyListState()
                lazyState = rememberedLazyState
                ReturnToNarrationControl(
                    visible = true,
                    hidden = hidden,
                    onHiddenChange = { hidden = it },
                    onReturnToPlayback = {},
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        LazyColumn(state = rememberedLazyState, modifier = Modifier.fillMaxSize().testTag("reader-underlay")) {
                            items((0 until 20).toList()) { index ->
                                Text(
                                    "Underlay $index",
                                    Modifier.fillMaxWidth().height(80.dp).clickable { underlayTaps++ }
                                )
                            }
                        }
                    }
                )
            }
        }

        compose.waitForIdle()
        val before = lazyState.firstVisibleItemIndex to lazyState.firstVisibleItemScrollOffset
        val hiddenNode = compose.onNodeWithContentDescription("Return to playback control hidden")
        hiddenNode.performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals(1, underlayTaps)
        hiddenNode.performTouchInput { swipeUp() }
        compose.waitForIdle()
        val after = lazyState.firstVisibleItemIndex to lazyState.firstVisibleItemScrollOffset
        assertTrue(hidden)
        assertTrue(after.first > before.first || after.second > before.second)
        compose.onNodeWithTag("reader-underlay").assertIsDisplayed()
        assertEquals(1, underlayTaps)
        // A human horizontal swipe has some vertical drift. The former Main
        // pass detector lost this gesture to the underlying scrollable.
        val scrollBeforeRestore = lazyState.firstVisibleItemIndex to lazyState.firstVisibleItemScrollOffset
        hiddenNode.performTouchInput {
            swipe(Offset(width * 0.9f, height * 0.75f), Offset(width * 0.1f, height * 0.15f))
        }
        compose.waitForIdle()
        assertTrue(!hidden)
        assertEquals(scrollBeforeRestore, lazyState.firstVisibleItemIndex to lazyState.firstVisibleItemScrollOffset)
        assertEquals(1, underlayTaps)
        compose.onNodeWithText("Back to playback").assertIsDisplayed()
    }

    @Test fun `hidden diagonal vertical gesture restores neither pill nor playback`() {
        var hidden by mutableStateOf(true)
        var returned = 0
        var underlayTaps by mutableIntStateOf(0)
        lateinit var lazyState: LazyListState
        compose.setContent {
            MaterialTheme {
                val rememberedLazyState = rememberLazyListState()
                lazyState = rememberedLazyState
                ReturnToNarrationControl(
                    visible = true,
                    hidden = hidden,
                    onHiddenChange = { hidden = it },
                    onReturnToPlayback = { returned++ },
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        LazyColumn(state = rememberedLazyState, modifier = Modifier.fillMaxSize()) {
                            items((0 until 30).toList()) { index ->
                                Text("Underlay $index", Modifier.fillMaxWidth().height(80.dp).clickable { underlayTaps++ })
                            }
                        }
                    }
                )
            }
        }
        compose.waitForIdle()
        val before = lazyState.firstVisibleItemIndex to lazyState.firstVisibleItemScrollOffset
        compose.onNodeWithContentDescription("Return to playback control hidden")
            .performTouchInput { swipe(center, center + Offset(-80f, -110f)) }
        compose.waitForIdle()
        val after = lazyState.firstVisibleItemIndex to lazyState.firstVisibleItemScrollOffset
        assertTrue(hidden)
        assertEquals(0, returned)
        assertEquals(0, underlayTaps)
        assertTrue(after.first > before.first || after.second > before.second)
    }

    @Config(sdk = [35], qualifiers = "w412dp-h892dp-mdpi")
    @Test fun `pill label stays on one readable line at large font scale`() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.3f)) {
                MaterialTheme {
                    ReturnToNarrationControl(
                        visible = true,
                        hidden = false,
                        onHiddenChange = {},
                        onReturnToPlayback = {},
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        compose.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Back to playback").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        val layout = layouts.single()
        assertEquals("Back to playback".length, layout.getLineEnd(0))
        assertTrue(!layout.isLineEllipsized(0))
        assertTrue(!layout.didOverflowHeight)
        // Native intrinsic width can exceed the rounded measured width by a
        // fraction of a pixel. Check actual glyph bounds for clipping instead.
        "Back to playback".indices.forEach { index ->
            assertTrue(layout.getBoundingBox(index).right <= layout.size.width)
        }
    }

    @Test fun `content keeps one remembered identity through visibility changes`() {
        var visible by mutableStateOf(false)
        var hidden by mutableStateOf(false)
        var firstIdentity: Any? = null
        var identityStable = true
        compose.setContent {
            MaterialTheme {
                ReturnToNarrationControl(
                    visible = visible,
                    hidden = hidden,
                    onHiddenChange = { hidden = it },
                    onReturnToPlayback = {},
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        val identity = remember { Any() }
                        if (firstIdentity == null) firstIdentity = identity
                        else if (firstIdentity !== identity) identityStable = false
                        Text("Reader content")
                    }
                )
            }
        }
        compose.waitForIdle()
        visible = true
        compose.waitForIdle()
        hidden = true
        compose.waitForIdle()
        compose.onNodeWithText("Reader content").assertIsDisplayed()
        assertTrue(identityStable)
    }

    @Test fun `accessibility actions hide and restore without invoking playback`() {
        var hidden by mutableStateOf(false)
        var returned = 0
        compose.setContent {
            MaterialTheme {
                ReturnToNarrationControl(
                    visible = true,
                    hidden = hidden,
                    onHiddenChange = { hidden = it },
                    onReturnToPlayback = { returned++ },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        val hideActions = compose.onNodeWithText("Back to playback").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        compose.runOnIdle { hideActions.single { it.label == "Hide return to playback control" }.action() }
        compose.waitForIdle()
        assertTrue(hidden)
        val restoreActions = compose.onNodeWithContentDescription("Return to playback control hidden")
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { restoreActions.single { it.label == "Restore return to playback control" }.action() }
        compose.waitForIdle()
        compose.onNodeWithText("Back to playback").assertIsDisplayed()
        assertEquals(0, returned)
    }
}
