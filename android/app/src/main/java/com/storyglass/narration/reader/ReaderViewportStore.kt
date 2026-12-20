package com.storyglass.narration.reader

import android.content.Context

/** Numeric viewport state for one book; it never contains canonical text. */
data class ReaderViewportAnchor(
    val paragraphStart: Int,
    val paragraphScrollOffsetPx: Int,
    val visibleCanonicalOffset: Int,
    val visibleLineTopPx: Float,
    val viewportWidthPx: Int,
    val textScalePercent: Int,
    val density: Float,
    val fontScale: Float,
    val followSuspended: Boolean
) {
    fun isValid(canonicalLength: Int): Boolean =
        canonicalLength > 0 &&
            paragraphStart in 0..canonicalLength &&
            paragraphScrollOffsetPx >= 0 &&
            visibleCanonicalOffset in 0..canonicalLength &&
            visibleLineTopPx.isFinite() &&
            viewportWidthPx >= 0 &&
            textScalePercent > 0 &&
            density.isFinite() && density > 0f &&
            fontScale.isFinite() && fontScale > 0f
}

/** Persists only a validated, per-book viewport anchor in app preferences. */
class ReaderViewportStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** Following geometry becomes stale when narration advances with the app in the background. */
    fun loadForReading(bookId: String, canonicalLength: Int, manualReading: Boolean): ReaderViewportAnchor? =
        if (manualReading) load(bookId, canonicalLength) else null

    fun load(bookId: String, canonicalLength: Int): ReaderViewportAnchor? {
        if (bookId.isBlank() || canonicalLength <= 0) return null
        val values = preferences.getString(key(bookId), null)?.split('|') ?: return null
        if (values.size != VALUE_COUNT || values[0] != FORMAT_VERSION) return null
        return runCatching {
            val storedLength = values[1].toInt()
            val anchor = ReaderViewportAnchor(
                paragraphStart = values[2].toInt(),
                paragraphScrollOffsetPx = values[3].toInt(),
                visibleCanonicalOffset = values[4].toInt(),
                visibleLineTopPx = values[5].toFloat(),
                viewportWidthPx = values[6].toInt(),
                textScalePercent = values[7].toInt(),
                density = values[8].toFloat(),
                fontScale = values[9].toFloat(),
                followSuspended = when (values[10]) {
                    "0" -> false
                    "1" -> true
                    else -> error("invalid follow flag")
                }
            )
            anchor.takeIf { storedLength == canonicalLength && it.isValid(canonicalLength) }
        }.getOrNull()
    }

    /** Returns false without overwriting a valid snapshot when validation fails. */
    fun save(bookId: String, canonicalLength: Int, anchor: ReaderViewportAnchor): Boolean {
        if (bookId.isBlank() || !anchor.isValid(canonicalLength)) return false
        preferences.edit().putString(key(bookId), buildString {
            append(FORMAT_VERSION).append('|')
            append(canonicalLength).append('|')
            append(anchor.paragraphStart).append('|')
            append(anchor.paragraphScrollOffsetPx).append('|')
            append(anchor.visibleCanonicalOffset).append('|')
            append(anchor.visibleLineTopPx).append('|')
            append(anchor.viewportWidthPx).append('|')
            append(anchor.textScalePercent).append('|')
            append(anchor.density).append('|')
            append(anchor.fontScale).append('|')
            append(if (anchor.followSuspended) 1 else 0)
        }).apply()
        return true
    }

    fun clear(bookId: String) {
        if (bookId.isNotBlank()) preferences.edit().remove(key(bookId)).apply()
    }

    private fun key(bookId: String): String = "$KEY_PREFIX$bookId"

    companion object {
        const val PREFERENCES_NAME = "reader_viewport_v1"
        private const val KEY_PREFIX = "book:"
        private const val FORMAT_VERSION = "v1"
        private const val VALUE_COUNT = 11
    }
}
