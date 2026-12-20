package com.storyglass.narration

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.view.WindowManager
import androidx.core.content.ContextCompat

/** Window-scoped charger lease, independent of the reader's narration View lease. */
internal class ChargingScreenAwake(private val activity: Activity) {
    private var resumed = false
    private var ownsFlag = false
    private val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) applyBattery(intent)
        }
    }

    fun resume() {
        if (resumed) return
        resumed = true
        // The sticky system battery state includes charging/full on any external
        // power source. Do not use STATUS_CHARGING alone: a full, plugged-in
        // phone should still keep the app awake.
        val initial = ContextCompat.registerReceiver(activity, receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        applyBattery(initial)
    }

    fun pause() {
        if (resumed) {
            resumed = false
            activity.unregisterReceiver(receiver)
        }
        release()
    }

    private fun applyBattery(intent: Intent?) {
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        if (resumed && plugged != 0) {
            if (activity.window.attributes.flags and flag == 0) {
                activity.window.addFlags(flag)
                ownsFlag = true
            }
        } else release()
    }

    private fun release() {
        if (ownsFlag) activity.window.clearFlags(flag)
        ownsFlag = false
    }
}
