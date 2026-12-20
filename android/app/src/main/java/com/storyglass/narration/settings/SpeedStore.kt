package com.storyglass.narration.settings

import android.content.Context
import com.storyglass.narration.core.SpeedSetting

class SpeedStore(context: Context) {
    private val prefs = context.getSharedPreferences("narration_settings", Context.MODE_PRIVATE)
    fun load(): Int = when {
        prefs.contains(KEY) -> SpeedSetting.normalize(prefs.getInt(KEY, SpeedSetting.DEFAULT))
        prefs.contains(LEGACY_KEY) -> SpeedSetting.fromLegacyTenths(prefs.getInt(LEGACY_KEY, SpeedSetting.DEFAULT / 2))
        else -> SpeedSetting.DEFAULT
    }

    fun loadMultiplier(): Float = SpeedSetting.multiplier(load())

    fun save(value: Int): Int = SpeedSetting.normalize(value).also { prefs.edit().putInt(KEY, it).apply() }

    private companion object {
        const val KEY = "speed_twentieths"
        const val LEGACY_KEY = "speed_tenths"
    }
}
