package com.storyglass.narration.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

sealed interface FollowAction {
    data object None : FollowAction
    data class ScrollToCanonical(
        val offset: Int,
        val targetFraction: Float = ReaderFollowController.TARGET_FRACTION
    ) : FollowAction
}

class ReaderFollowController {
    var suspended: Boolean by mutableStateOf(false)
        private set

    /** Manual reading owns the viewport until the reader explicitly recenters. */
    fun onUserScroll(@Suppress("UNUSED_PARAMETER") playing: Boolean = true) { suspended = true }
    fun recenter() { suspended = false }

    fun onNarrationEvent(offset: Int, visibleFraction: Float?, playing: Boolean, foreground: Boolean): FollowAction {
        if (!playing || !foreground || suspended) return FollowAction.None
        if (visibleFraction != null && visibleFraction in LOWER_FRACTION..UPPER_FRACTION) return FollowAction.None
        return FollowAction.ScrollToCanonical(offset.coerceAtLeast(0))
    }

    companion object {
        const val TARGET_FRACTION = 0.75f
        const val LOWER_FRACTION = 0.70f
        const val UPPER_FRACTION = 0.82f
        const val FINISH_LOWER_FRACTION = 0.73f
        const val FINISH_UPPER_FRACTION = 0.77f
    }
}
