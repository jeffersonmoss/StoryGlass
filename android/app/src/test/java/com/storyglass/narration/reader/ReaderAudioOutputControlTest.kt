package com.storyglass.narration.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import com.storyglass.narration.createReaderComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.storyglass.narration.playback.NarrationOutputState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderAudioOutputControlTest {
    @get:Rule val compose = createReaderComposeRule()

    @Test fun tappingLabelOrSwitchChangesOneAccessibleControl() {
        val requests = mutableListOf<Boolean>()
        compose.setContent {
            var enabled by remember { mutableStateOf(false) }
            MaterialTheme {
                ReaderAudioOutputControl(NarrationOutputState(enabled, true), false, onSpeakerOutput = {
                    requests += it
                    enabled = it
                })
            }
        }
        compose.onNodeWithTag("reader-play-out-loud").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("reader-play-out-loud").performClick().assertIsOff()
        assertEquals(listOf(true, false), requests)
    }

    @Test fun unavailableOrPendingControlIsDisabledAndFailureIsVisible() {
        var calls = 0
        var state by mutableStateOf(NarrationOutputState(false, false, "Phone speaker unavailable"))
        var changing by mutableStateOf(false)
        compose.setContent {
            MaterialTheme { ReaderAudioOutputControl(state, changing, onSpeakerOutput = { calls++ }) }
        }
        compose.onNodeWithTag("reader-play-out-loud").assertIsNotEnabled().performClick()
        compose.onNodeWithText("Phone speaker unavailable").assertExists()
        compose.runOnIdle { state = NarrationOutputState(true, true); changing = true }
        compose.onNodeWithTag("reader-play-out-loud").assertIsNotEnabled().performClick()
        assertEquals(0, calls)
    }

    @Test fun adjacentKeepAwakeSwitchIsIndependentOfSpeakerSelectionAndAvailability() {
        var speaker by mutableStateOf(false)
        var keepAwake by mutableStateOf(false)
        var changing by mutableStateOf(false)
        val speakerRequests = mutableListOf<Boolean>()
        val awakeRequests = mutableListOf<Boolean>()
        compose.setContent {
            MaterialTheme {
                ReaderAudioOutputControl(NarrationOutputState(speaker, true), changing,
                    onSpeakerOutput = { speakerRequests += it; speaker = it },
                    keepAwake = keepAwake,
                    onKeepAwakeChange = { awakeRequests += it; keepAwake = it })
            }
        }
        val speakerNode = compose.onNodeWithTag("reader-play-out-loud")
        val awakeNode = compose.onNodeWithTag("reader-keep-awake")
        speakerNode.assertIsOff()
        awakeNode.assertIsOff().performClick().assertIsOn()
        speakerNode.assertIsOff().performClick().assertIsOn()
        val speakerBounds = speakerNode.fetchSemanticsNode().boundsInRoot
        val awakeBounds = awakeNode.fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(awakeBounds.left >= speakerBounds.right)
        compose.runOnIdle { changing = true }
        speakerNode.assertIsNotEnabled()
        awakeNode.performClick().assertIsOff()
        assertEquals(listOf(true), speakerRequests)
        assertEquals(listOf(true, false), awakeRequests)
    }
}
