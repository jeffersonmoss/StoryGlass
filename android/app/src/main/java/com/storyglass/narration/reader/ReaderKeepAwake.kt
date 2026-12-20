package com.storyglass.narration.reader

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

class ReaderKeepAwakeStore(context: Context) {
    private val preferences = context.getSharedPreferences("reader_presentation", Context.MODE_PRIVATE)
    fun load(): Boolean = preferences.getBoolean(KEY, false)
    fun save(enabled: Boolean) { preferences.edit().putBoolean(KEY, enabled).apply() }

    companion object { internal const val KEY = "keep_awake" }
}

/** The preference survives pauses/focus loss; the view lease exists only during focused narration. */
@Composable fun ReaderKeepAwake(enabled: Boolean, narrationPlaying: Boolean, followingNarration: Boolean) {
    val view = LocalView.current
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = enabled && narrationPlaying && followingNarration &&
        state.isAtLeast(Lifecycle.State.RESUMED) && LocalWindowInfo.current.isWindowFocused
    DisposableEffect(view, active) {
        val previous = view.keepScreenOn
        if (active) view.keepScreenOn = true
        onDispose {
            if (active) view.keepScreenOn = previous
        }
    }
}
