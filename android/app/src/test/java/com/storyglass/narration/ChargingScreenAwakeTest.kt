package com.storyglass.narration

import android.app.Activity
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import android.view.WindowManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChargingScreenAwakeTest {
    private val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    private fun isAwake(activity: Activity) = activity.window.attributes.flags and flag != 0

    @Suppress("DEPRECATION")
    private fun power(activity: Activity, plugged: Int, status: Int = BatteryManager.BATTERY_STATUS_CHARGING) {
        activity.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_PLUGGED, plugged)
            putExtra(BatteryManager.EXTRA_STATUS, status)
        })
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun pluggedInForegroundFullAndChargingStayAwakeWithoutNarration() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val lease = ChargingScreenAwake(activity)
        power(activity, BatteryManager.BATTERY_PLUGGED_AC, BatteryManager.BATTERY_STATUS_FULL)
        lease.resume()
        assertTrue(isAwake(activity))
        power(activity, 0, BatteryManager.BATTERY_STATUS_DISCHARGING)
        assertFalse(isAwake(activity))
        power(activity, BatteryManager.BATTERY_PLUGGED_USB)
        assertTrue(isAwake(activity))
        lease.pause()
        assertFalse(isAwake(activity))
        power(activity, BatteryManager.BATTERY_PLUGGED_WIRELESS)
        assertFalse(isAwake(activity))
        lease.resume()
        assertTrue(isAwake(activity))
        lease.pause()
        assertFalse(isAwake(activity))
    }

    @Test fun doesNotClearAnotherWindowRequestOrNarrationViewLease() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val lease = ChargingScreenAwake(activity)
        activity.window.addFlags(flag)
        activity.window.decorView.keepScreenOn = true
        power(activity, BatteryManager.BATTERY_PLUGGED_AC)
        lease.resume()
        power(activity, 0)
        assertTrue(isAwake(activity))
        lease.pause()
        assertTrue(isAwake(activity))
        assertTrue(activity.window.decorView.keepScreenOn)
    }
}
