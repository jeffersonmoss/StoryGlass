package com.storyglass.narration.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/** A bounded communication-device lease used only while one Pocket Ask is recording. */
class PocketCommunicationRoute(
    private val context: Context,
    private val audioManager: AudioManager,
    private val handler: Handler
) {
    private var generation = 0L
    private var previousDevice: AudioDeviceInfo? = null
    private var listener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var leased = false
    val ownsCommunicationMode: Boolean get() = leased

    fun acquire(onReady: (headsetMicSelected: Boolean) -> Unit) {
        release()
        val token = ++generation
        if (NarrationAudioFocus.isCallAudioMode(audioManager.mode)) {
            onReady(false)
            return
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val target = runCatching {
                preferredHeadset(audioManager.availableCommunicationDevices)
            }.getOrNull()
            if (target == null) {
                onReady(false)
                return
            }
            previousDevice = runCatching { audioManager.communicationDevice }.getOrNull()
            leased = true
            if (!runCatching {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    true
                }.getOrDefault(false)) {
                finishAcquire(token, false, onReady)
                return
            }
            val routeListener = AudioManager.OnCommunicationDeviceChangedListener { selected ->
                if (token == generation && selected?.id == target.id) finishAcquire(token, true, onReady)
            }
            listener = routeListener
            if (runCatching {
                    audioManager.addOnCommunicationDeviceChangedListener(context.mainExecutor, routeListener)
                    true
                }.getOrDefault(false).not()) {
                finishAcquire(token, false, onReady)
                return
            }
            val requested = runCatching { audioManager.setCommunicationDevice(target) }.getOrDefault(false)
            if (!requested) {
                finishAcquire(token, false, onReady)
                return
            }
            if (runCatching { audioManager.communicationDevice?.id == target.id }.getOrDefault(false)) {
                finishAcquire(token, true, onReady)
            } else {
                handler.postDelayed({ finishAcquire(token, false, onReady) }, ROUTE_TIMEOUT_MS)
            }
        } else {
            @Suppress("DEPRECATION")
            if (!audioManager.isBluetoothScoAvailableOffCall) {
                onReady(false)
                return
            }
            leased = true
            if (!runCatching {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    true
                }.getOrDefault(false)) {
                finishAcquire(token, false, onReady)
                return
            }
            @Suppress("DEPRECATION")
            runCatching { audioManager.startBluetoothSco() }
            handler.postDelayed({
                @Suppress("DEPRECATION")
                finishAcquire(token, audioManager.isBluetoothScoOn, onReady)
            }, LEGACY_SCO_WAIT_MS)
        }
    }

    fun release() {
        generation++
        listener?.let { current ->
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { audioManager.removeOnCommunicationDeviceChangedListener(current) }
            }
        }
        listener = null
        if (leased) {
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    val previous = previousDevice
                    val restored = previous != null && runCatching {
                        audioManager.availableCommunicationDevices.any { it.id == previous.id } &&
                            audioManager.setCommunicationDevice(previous)
                    }.getOrDefault(false)
                    if (!restored) runCatching { audioManager.clearCommunicationDevice() }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { audioManager.stopBluetoothSco() }
                }
            } finally {
                runCatching { audioManager.mode = AudioManager.MODE_NORMAL }
                previousDevice = null
                leased = false
            }
        }
    }

    private fun finishAcquire(token: Long, routed: Boolean, onReady: (Boolean) -> Unit) {
        if (token != generation) return
        generation++
        listener?.let { current ->
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { audioManager.removeOnCommunicationDeviceChangedListener(current) }
            }
        }
        listener = null
        if (!routed) release()
        onReady(routed)
    }

    private fun preferredHeadset(devices: List<AudioDeviceInfo>): AudioDeviceInfo? =
        devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private companion object {
        const val ROUTE_TIMEOUT_MS = 1_500L
        const val LEGACY_SCO_WAIT_MS = 1_000L
    }
}
