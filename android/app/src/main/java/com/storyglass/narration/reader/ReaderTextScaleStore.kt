package com.storyglass.narration.reader

import android.content.Context
class ReaderTextScaleStore(context: Context) {
    private val preferences = context.getSharedPreferences("reader_presentation", Context.MODE_PRIVATE)
    fun load(): Int = normalize(preferences.getInt(KEY, DEFAULT))
    fun save(percent: Int): Int = normalize(percent).also { preferences.edit().putInt(KEY, it).apply() }
    fun step(current: Int, direction: Int): Int {
        val index = STEPS.indexOf(normalize(current))
        return save(STEPS[(index + direction.coerceIn(-1, 1)).coerceIn(STEPS.indices)])
    }
    fun reset(): Int = save(DEFAULT)
    fun pinchOnRelease(current: Int, zoom: Float, pointerCount: Int, touchExploration: Boolean): Int {
        if (pointerCount < 2 || touchExploration || !zoom.isFinite() || zoom <= 0f) return normalize(current)
        return when {
            zoom >= PINCH_UP_THRESHOLD -> step(current, 1)
            zoom <= PINCH_DOWN_THRESHOLD -> step(current, -1)
            else -> normalize(current)
        }
    }

    companion object {
        private const val KEY = "text_scale_percent"
        const val MIN = 75
        const val MAX = 200
        const val DEFAULT = 100
        const val PINCH_UP_THRESHOLD = 1.08f
        const val PINCH_DOWN_THRESHOLD = 0.926f
        val STEPS = intArrayOf(75, 85, 100, 115, 135, 165, 200)
        fun normalize(value: Int): Int = STEPS.minWithOrNull(
            compareBy<Int> { kotlin.math.abs(it - value) }.thenBy { it }
        ) ?: DEFAULT
    }
}
