package com.storyglass.narration.caption

import android.content.Context

class CaptionTextSizeStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun load(): Int = preferences.getInt(TEXT_SIZE_SP, DEFAULT_SP).coerceIn(MIN_SP, MAX_SP)

    fun step(current: Int, direction: Int): Int {
        val next = (current + direction * STEP_SP).coerceIn(MIN_SP, MAX_SP)
        preferences.edit().putInt(TEXT_SIZE_SP, next).apply()
        return next
    }

    companion object {
        const val MIN_SP = 16
        const val MAX_SP = 52
        const val DEFAULT_SP = 20
        private const val STEP_SP = 2
        private const val PREFERENCES = "caption_display"
        private const val TEXT_SIZE_SP = "text_size_sp"
    }
}
