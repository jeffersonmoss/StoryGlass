package com.storyglass.narration.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import androidx.media3.session.SessionCommand

object NarrationOutputCommands {
    const val GET = "com.storyglass.narration.GET_AUDIO_OUTPUT"
    const val SET = "com.storyglass.narration.SET_AUDIO_OUTPUT"
    const val SPEAKER = "phone_speaker"
    const val AVAILABLE = "speaker_available"
    const val MESSAGE = "output_message"
    val get = SessionCommand(GET, Bundle.EMPTY)
    val set = SessionCommand(SET, Bundle.EMPTY)
}

data class NarrationOutputState(
    val speaker: Boolean = false,
    val available: Boolean = false,
    val message: String? = null
) {
    fun toBundle() = Bundle().apply {
        putBoolean(NarrationOutputCommands.SPEAKER, speaker)
        putBoolean(NarrationOutputCommands.AVAILABLE, available)
        putString(NarrationOutputCommands.MESSAGE, message)
    }

    companion object {
        fun fromBundle(bundle: Bundle) = NarrationOutputState(
            bundle.getBoolean(NarrationOutputCommands.SPEAKER),
            bundle.getBoolean(NarrationOutputCommands.AVAILABLE),
            bundle.getString(NarrationOutputCommands.MESSAGE)
        )
    }
}

/** Per-player media routing only. Does not change Bluetooth profiles, call routing or playback. */
class NarrationOutputRoute(
    context: Context,
    private val audioManager: AudioManager,
    private val handler: Handler,
    private val setPreferredDevice: (AudioDeviceInfo?) -> Unit,
    private val onDevicesChanged: (Int) -> Unit = {}
) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private var speaker = preferences.getBoolean(SPEAKER_KEY, false)
    private var registered = false
    private var closed = false
    private var message: String? = null
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = devicesChanged(addedDevices, 1)
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = devicesChanged(removedDevices, -1)
    }

    fun start() {
        check(!closed)
        if (registered) return
        audioManager.registerAudioDeviceCallback(callback, handler)
        registered = true
        // Default mode leaves the user's system-selected output alone.
        if (speaker) applyRoute()
    }

    fun state() = NarrationOutputState(speaker, speakerDevice() != null, message)

    fun prefersSpeaker(): Boolean = speaker

    fun select(useSpeaker: Boolean): Boolean {
        if (closed) return false
        val target = if (useSpeaker) speakerDevice() else null
        if (useSpeaker && target == null) {
            message = "Phone speaker unavailable"
            return false
        }
        return try {
            setPreferredDevice(target)
            speaker = useSpeaker
            preferences.edit().putBoolean(SPEAKER_KEY, speaker).apply()
            message = null
            true
        } catch (_: RuntimeException) {
            message = "Could not change audio output"
            false
        }
    }

    fun close() {
        if (closed) return
        closed = true
        if (registered) audioManager.unregisterAudioDeviceCallback(callback)
        registered = false
    }

    private fun devicesChanged(devices: Array<out AudioDeviceInfo>, direction: Int) {
        if (closed) return
        val types = devices.filter { it.isSink }.fold(0) { mask, device ->
            mask or (1 shl device.type.coerceIn(0, 30))
        }
        // Fixed type bitmask only: no Bluetooth names, addresses or identifiers.
        runCatching { onDevicesChanged(types * direction) }
        if (!closed && speaker) applyRoute()
    }

    private fun applyRoute() {
        val target = speakerDevice()
        if (target == null) {
            message = "Phone speaker unavailable"
            return
        }
        try {
            setPreferredDevice(target)
            message = null
        } catch (_: RuntimeException) {
            message = "Could not change audio output"
        }
    }

    private fun speakerDevice(): AudioDeviceInfo? = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }.getOrNull()

    companion object {
        const val PREFERENCES = "narration_output_v1"
        private const val SPEAKER_KEY = "phone_speaker"
    }
}
