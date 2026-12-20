package com.storyglass.narration.reader

import android.content.Context

/** Stores the reader's per-book return-control visibility choice. */
class ReturnControlVisibilityStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES,
        Context.MODE_PRIVATE
    )

    fun load(bookId: String): Boolean = preferences.getBoolean(key(bookId), false)

    fun save(bookId: String, hidden: Boolean) {
        preferences.edit().putBoolean(key(bookId), hidden).apply()
    }

    private fun key(bookId: String): String = "$KEY_PREFIX$bookId"

    private companion object {
        const val PREFERENCES = "reader_presentation"
        const val KEY_PREFIX = "return_control_hidden:"
    }
}
