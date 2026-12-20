package com.storyglass.narration.chat

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.storyglass.narration.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Deterministic arbitration between the root double-tap return and the transcript-background
 * single tap that arms dictation. Uses the gesture seams directly so no microphone is involved.
 */
class GeneratedAskGestureArbitrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private var taps = 0
    private var returns = 0
    private var buttonClicks = 0

    private fun content() {
        val arbiter = AskGestureArbiter()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(Modifier.fillMaxSize().askDoubleTapReturn(arbiter) { returns++ }) {
                    Button(onClick = { buttonClicks++ }, modifier = Modifier.testTag("control")) {
                        Text("Control")
                    }
                    Box(
                        Modifier.fillMaxSize().testTag("transcript")
                            .askBackgroundTap(enabled = true, arbiter = arbiter) { taps++ }
                    ) {
                        LazyColumn(Modifier.fillMaxSize().testTag("list")) {
                            items((1..60).toList()) { index ->
                                Text("Turn $index", Modifier.fillMaxWidth().height(40.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun backgroundSingleTapArmsDictationAndTheNextOneEndsIt() {
        content()
        compose.onNodeWithTag("transcript").performTouchInput { down(center); up() }
        compose.waitUntil(5_000L) { taps == 1 }
        compose.onNodeWithTag("transcript").performTouchInput { down(center); up() }
        compose.waitUntil(5_000L) { taps == 2 }
        assertEquals(0, returns)
    }

    @Test fun doubleTapReturnsToReaderAndNeverArmsDictation() {
        content()
        compose.onNodeWithTag("transcript").performTouchInput {
            down(center); up(); advanceEventTime(100L); down(center); up()
        }
        compose.waitUntil(5_000L) { returns == 1 }
        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()
        Thread.sleep(1_000L)
        assertEquals(0, taps)
    }

    @Test fun controlsAndScrollingNeverArmDictation() {
        content()
        compose.onNodeWithTag("control").performClick()
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        compose.waitForIdle()
        Thread.sleep(1_000L)
        assertEquals(1, buttonClicks)
        assertEquals(0, taps)
        assertEquals(0, returns)
    }

    @Test fun repeatedScrollsNeverMasqueradeAsDoubleTapReturn() {
        content()
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        compose.onNodeWithTag("list").performTouchInput { swipeUp() }
        compose.waitForIdle()
        Thread.sleep(1_000L)
        assertEquals(0, taps)
        assertEquals(0, returns)
    }

    @Test fun disabledBackgroundGestureLeavesTapsInert() {
        val arbiter = AskGestureArbiter()
        var disabledTaps = 0
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(
                    Modifier.fillMaxSize().testTag("explored")
                        .askBackgroundTap(enabled = false, arbiter = arbiter) { disabledTaps++ }
                ) { Text("Transcript") }
            }
        }
        compose.onNodeWithText("Transcript").performTouchInput { down(center); up() }
        compose.waitForIdle()
        Thread.sleep(1_000L)
        assertEquals(0, disabledTaps)
    }
}
