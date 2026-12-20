package com.storyglass.narration.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

private const val SWIPE_THRESHOLD_DP = 48
private const val CONTROL_MIN_WIDTH_DP = 184

internal enum class ReturnControlSwipe { NONE, HIDE, RESTORE }

/** Classifies only deliberate horizontal gestures; taps and vertical scrolling pass through. */
internal fun classifyReturnControlSwipe(
    hidden: Boolean,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    threshold: Float = SWIPE_THRESHOLD_DP.toFloat()
): ReturnControlSwipe {
    val dx = endX - startX
    val dy = endY - startY
    if (abs(dx) < threshold || abs(dx) <= abs(dy)) return ReturnControlSwipe.NONE
    return when {
        !hidden && dx > 0f -> ReturnControlSwipe.HIDE
        hidden && dx < 0f -> ReturnControlSwipe.RESTORE
        else -> ReturnControlSwipe.NONE
    }
}

/**
 * A return control that can be dismissed without changing playback or reading position.
 * The hidden hit zone is transparent and consumes only a qualifying horizontal swipe.
 */
@Composable
fun ReturnToNarrationControl(
    visible: Boolean,
    hidden: Boolean,
    onHiddenChange: (Boolean) -> Unit,
    onReturnToPlayback: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissNarrationPosition: () -> Unit = {},
    content: @Composable () -> Unit = {}
) {
    var controlBounds by remember { mutableStateOf<Rect?>(null) }
    val controlWidth = (CONTROL_MIN_WIDTH_DP * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    Box(
        modifier = modifier.fillMaxSize().returnControlSwipe(
            visible = visible,
            hidden = hidden,
            controlBounds = controlBounds,
            onHiddenChange = onHiddenChange
        )
    ) {
        content()
        if (visible) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(controlWidth + 64.dp)
                    .height(56.dp)
                    .onGloballyPositioned { controlBounds = it.boundsInParent() }
            ) {
                if (hidden) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics {
                                contentDescription = "Return to playback control hidden"
                                customActions = listOf(
                                    CustomAccessibilityAction("Restore return to playback control") {
                                        onHiddenChange(false)
                                        true
                                    }
                                )
                            }
                    )
                } else {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = {
                                onHiddenChange(true)
                                onDismissNarrationPosition()
                            },
                            colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                                containerColor = Color.Black,
                                contentColor = Color.White
                            ),
                            shape = MaterialTheme.shapes.small,
                            border = androidx.compose.foundation.BorderStroke(1.5.dp, Color.White),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                            modifier = Modifier.size(56.dp).semantics {
                                contentDescription = "Pause narration and keep reading here"
                            }
                        ) {
                            Text("×", fontSize = 20.sp, color = Color.White)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onReturnToPlayback,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Black,
                                contentColor = Color.White
                            ),
                            shape = MaterialTheme.shapes.small,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.width(controlWidth).height(56.dp).semantics {
                                customActions = listOf(
                                    CustomAccessibilityAction("Hide return to playback control") {
                                        onHiddenChange(true)
                                        true
                                    }
                                )
                            }
                        ) {
                            Text("Back to playback", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.returnControlSwipe(
    visible: Boolean,
    hidden: Boolean,
    controlBounds: Rect?,
    onHiddenChange: (Boolean) -> Unit
): Modifier = pointerInput(visible, hidden, controlBounds) {
    val threshold = SWIPE_THRESHOLD_DP.dp.toPx()
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (!visible || controlBounds?.contains(down.position) != true) {
            do {
                val event = awaitPointerEvent(PointerEventPass.Main)
            } while (event.changes.any { it.pressed })
            return@awaitEachGesture
        }
        var handled = false
        var cancelled = false
        var horizontalClaimed = false
        while (true) {
            // Arbitrate before the LazyColumn/underlay consumes vertical drag
            // deltas. Once the direction is clearly vertical, stop observing
            // so the normal scroll/tap path remains untouched.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            if (!handled && !cancelled) {
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (!horizontalClaimed && maxOf(abs(dx), abs(dy)) >= touchSlop && abs(dy) > abs(dx)) {
                    cancelled = true
                    continue
                }
                if (!horizontalClaimed && abs(dx) > touchSlop && abs(dx) > abs(dy) &&
                    (if (hidden) dx < 0 else dx > 0)) horizontalClaimed = true
                // Claim horizontal intent before a little vertical drift can
                // start the underlying LazyColumn. Ordinary taps/scrolls pass.
                if (horizontalClaimed) change.consume()
                val result = classifyReturnControlSwipe(
                    hidden = hidden,
                    startX = down.position.x,
                    startY = down.position.y,
                    endX = change.position.x,
                    endY = change.position.y,
                    threshold = threshold
                )
                if (result != ReturnControlSwipe.NONE) {
                    handled = true
                    change.consume()
                    onHiddenChange(result == ReturnControlSwipe.HIDE)
                }
            }
        }
    }
}
