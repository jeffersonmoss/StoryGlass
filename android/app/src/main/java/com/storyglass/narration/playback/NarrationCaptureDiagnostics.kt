package com.storyglass.narration.playback

import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler

/** Observes capture configuration only: never opens a microphone or changes playback. */
internal class NarrationCaptureDiagnostics(
    private val manager: AudioManager,
    private val handler: Handler,
    private val onCount: (Int) -> Unit
) : AutoCloseable {
    private var registered = false
    private var closed = false
    private var lastCount: Int? = null
    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            report(configs?.size ?: -1)
        }
    }

    fun start() {
        if (closed || registered) return
        try {
            manager.registerAudioRecordingCallback(callback, handler)
            registered = true
            report(manager.activeRecordingConfigurations.size)
        } catch (_: RuntimeException) {
            // -1 explicitly means observation unavailable, never "no microphone".
            report(-1)
        }
    }

    private fun report(count: Int) {
        if (closed || lastCount == count) return
        lastCount = count
        runCatching { onCount(count) } // Diagnostics must not affect another app's capture.
    }

    override fun close() {
        if (closed) return
        closed = true
        if (registered) runCatching { manager.unregisterAudioRecordingCallback(callback) }
        registered = false
    }
}
