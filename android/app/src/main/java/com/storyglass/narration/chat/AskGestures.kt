package com.storyglass.narration.chat

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared record of accepted double taps, so a delayed transcript-background single tap can be
 * invalidated by the double tap it turned out to be the first half of.
 */
class AskGestureArbiter {
    private var lastDoubleTapUptimeMillis = Long.MIN_VALUE

    /** Records the uptime of the second pointer-up of an accepted double tap. */
    fun recordDoubleTap(uptimeMillis: Long) {
        if (uptimeMillis > lastDoubleTapUptimeMillis) lastDoubleTapUptimeMillis = uptimeMillis
    }

    /** A single-tap candidate survives only when no double tap landed at or after its own up. */
    fun singleTapSurvives(candidateUptimeMillis: Long): Boolean =
        lastDoubleTapUptimeMillis < candidateUptimeMillis
}

/**
 * Root double-tap-anywhere return to the reader. Observes pointer ups at [PointerEventPass.Initial]
 * so it wins over every child, and reports accepted double taps to [arbiter].
 */
internal fun Modifier.askDoubleTapReturn(
    arbiter: AskGestureArbiter,
    onDoubleTap: () -> Unit
): Modifier = pointerInput(arbiter, onDoubleTap) {
    val slop = viewConfiguration.touchSlop
    var previousUpTime = Long.MIN_VALUE
    var previousPosition = Offset.Unspecified
    awaitEachGesture {
        val initial = awaitPointerEvent(PointerEventPass.Initial)
        val down = initial.changes.firstOrNull { it.pressed && !it.previousPressed }
            ?: return@awaitEachGesture
        var moved = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if ((change.position - down.position).getDistance() > slop) moved = true
            if (change.changedToUp()) {
                if (!moved) {
                    val elapsed = change.uptimeMillis - previousUpTime
                    val close = previousPosition != Offset.Unspecified &&
                        (change.position - previousPosition).getDistance() <= slop * 3
                    if (elapsed in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis && close) {
                        arbiter.recordDoubleTap(change.uptimeMillis)
                        onDoubleTap()
                        previousUpTime = Long.MIN_VALUE
                        previousPosition = Offset.Unspecified
                    } else {
                        previousUpTime = change.uptimeMillis
                        previousPosition = change.position
                    }
                } else {
                    previousUpTime = Long.MIN_VALUE
                    previousPosition = Offset.Unspecified
                }
                break
            }
            if (!change.pressed) break
        }
    }
}

/**
 * Transcript-background single tap. Accepts only an unconsumed down/up pair at
 * [PointerEventPass.Main] that stayed within touch slop, then waits out the double-tap timeout and
 * fires only if [arbiter] recorded no double tap at or after the candidate up. Anything a control,
 * link, selection, or scroll consumed first is therefore never a dictation tap.
 */
internal fun Modifier.askBackgroundTap(
    enabled: Boolean,
    arbiter: AskGestureArbiter,
    onTap: () -> Unit
): Modifier = if (!enabled) this else pointerInput(arbiter, onTap) {
    val timeout = viewConfiguration.doubleTapTimeoutMillis
    val slop = viewConfiguration.touchSlop
    coroutineScope {
        val scope: CoroutineScope = this
        awaitEachGesture {
            // LazyColumn observes and may consume its down during Main even when the gesture ends
            // as a tap. Observe the down first, then let descendants reject drags/selection at
            // Final. Controls live outside this transcript surface.
            val initial = awaitPointerEvent(PointerEventPass.Initial)
            val down = initial.changes.firstOrNull { it.pressed && !it.previousPressed }
                ?: return@awaitEachGesture
            var rejected = false
            var candidateUptimeMillis = Long.MIN_VALUE
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) rejected = true
                if ((change.position - down.position).getDistance() > slop) rejected = true
                if (change.changedToUp()) {
                    if (!rejected) candidateUptimeMillis = change.uptimeMillis
                    break
                }
                if (!change.pressed) break
            }
            if (candidateUptimeMillis != Long.MIN_VALUE) {
                val candidate = candidateUptimeMillis
                scope.launch {
                    delay(timeout)
                    if (arbiter.singleTapSurvives(candidate)) onTap()
                }
            }
        }
    }
}

/** Touch exploration disables the ambient background gesture; the mic button stays available. */
@Composable
internal fun rememberTouchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }
    var enabled by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}
