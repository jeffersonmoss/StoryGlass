package com.storyglass.narration.playback

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/** One focus owner for every narration source. Focus callbacks never change source or seek. */
internal class NarrationAudioFocus(
    private val manager: AudioManager,
    private val handler: Handler,
    private val playbackRequested: () -> Boolean,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
    private val onFocusChange: (Int) -> Unit = {},
    private val onResumeCancelled: () -> Unit = {},
    private val ownsCommunicationMode: () -> Boolean = { false },
    private val onAudioModeChange: (Int) -> Unit = {}
) {
    private var held = false
    private var focusInterrupted = false
    private var callBlocked = false
    private var recheckFocusAfterCall = false
    private var permanentLoss = false
    private var resumeAfterInterruption = false
    private var released = false
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var lastAudioMode: Int? = null

    private val blocked: Boolean get() = focusInterrupted || callBlocked

    val awaitingFocusToResume: Boolean get() = resumeAfterInterruption

    internal val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::focusChanged, handler)
        .build()

    fun startMonitoringAudioMode() {
        if (released || modeListener != null) return
        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnModeChangedListener(::audioModeChanged)
            if (runCatching { manager.addOnModeChangedListener({ handler.post(it) }, listener) }.isSuccess) {
                modeListener = listener
            }
        }
        audioModeChanged(manager.mode)
    }

    private val modePoll = Runnable {
        if (!released && (playbackRequested() || resumeAfterInterruption)) audioModeChanged(manager.mode)
    }

    // Older Android versions have no mode callback. Poll only during playback or an interrupted resume.
    private fun scheduleModeCheck() {
        if (modeListener != null || released) return
        handler.removeCallbacks(modePoll)
        if (playbackRequested() || resumeAfterInterruption) {
            handler.postDelayed(modePoll, if (callBlocked) 1_000L else 500L)
        }
    }

    internal fun audioModeChanged(mode: Int) {
        if (released) return
        updateCallBlock(mode)
        resumeWhenUnblocked()
        scheduleModeCheck()
    }

    private fun updateCallBlock(mode: Int) {
        if (mode != lastAudioMode) {
            lastAudioMode = mode
            onAudioModeChange(mode)
        }
        val callActive = isCallAudioMode(mode, ownsCommunicationMode())
        if (callActive == callBlocked) return
        if (callActive) {
            rememberResumeIntent()
            recheckFocusAfterCall = true
        }
        callBlocked = callActive
        if (callActive && playbackRequested()) pause()
    }

    private fun rememberResumeIntent() {
        if (!blocked && !permanentLoss && playbackRequested()) resumeAfterInterruption = true
    }

    /** Explicit Play may reacquire after permanent loss. Internal READY callbacks may not. */
    fun userPlay() {
        permanentLoss = false
        if (blocked) resumeAfterInterruption = true
    }

    fun permitPlayback(): Boolean {
        if (released) return false
        updateCallBlock(manager.mode)
        scheduleModeCheck()
        return !blocked && !permanentLoss && acquireFocus()
    }

    private fun acquireFocus(): Boolean {
        if (recheckFocusAfterCall || !held) {
            val granted = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) {
                abandon()
                return false
            }
            held = true
            recheckFocusAfterCall = false
        }
        return true
    }

    private fun resumeWhenUnblocked() {
        if (blocked || !resumeAfterInterruption || permanentLoss) return
        // Ring/call focus and mode notifications can arrive in either order.
        updateCallBlock(manager.mode)
        if (blocked) return
        if (!acquireFocus()) {
            cancelResume()
            return
        }
        resumeAfterInterruption = false
        resume()
    }

    /** Pause/Stop, source replacement and service teardown revoke automatic resume. */
    fun cancelResume() {
        if (!resumeAfterInterruption) return
        resumeAfterInterruption = false
        if (!released) onResumeCancelled()
    }

    fun userPause() {
        cancelResume()
        if (!focusInterrupted) abandon()
    }

    internal fun focusChanged(change: Int) {
        if (released) return
        onFocusChange(change)
        if (change != AudioManager.AUDIOFOCUS_GAIN && !held) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                rememberResumeIntent()
                focusInterrupted = true
                if (!callBlocked || playbackRequested()) pause()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusInterrupted = false
                permanentLoss = true
                held = false
                cancelResume()
                pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (!focusInterrupted || permanentLoss) return
                updateCallBlock(manager.mode)
                focusInterrupted = false
                if (resumeAfterInterruption) resumeWhenUnblocked() else abandon()
            }
        }
        scheduleModeCheck()
    }

    private fun abandon() {
        if (held) manager.abandonAudioFocusRequest(request)
        held = false
    }

    fun release() {
        released = true
        handler.removeCallbacks(modePoll)
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener?.let { runCatching { manager.removeOnModeChangedListener(it) } }
        }
        modeListener = null
        cancelResume()
        abandon()
    }

    companion object {
        fun isCallAudioMode(mode: Int, ownsCommunicationMode: Boolean = false): Boolean = when (mode) {
            AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL,
            AudioManager.MODE_CALL_SCREENING, AudioManager.MODE_CALL_REDIRECT,
            AudioManager.MODE_COMMUNICATION_REDIRECT -> true
            AudioManager.MODE_IN_COMMUNICATION -> !ownsCommunicationMode
            else -> false
        }
    }
}
