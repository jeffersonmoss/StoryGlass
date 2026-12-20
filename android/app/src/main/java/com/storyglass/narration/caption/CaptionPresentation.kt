package com.storyglass.narration.caption

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

/**
 * In-memory display contract shared with playback. `displayText` may include a
 * bounded timing estimate for captions.
 */
data class CaptionDisplayFrame(
    val bookTitle: String,
    val displayText: String,
    val currentWordStart: Int,
    val currentWordEnd: Int,
    val revision: Long
)

object CaptionPresentation {
    fun text(frame: CaptionDisplayFrame, currentWordColor: Color): AnnotatedString {
        val start = frame.currentWordStart.coerceIn(0, frame.displayText.length)
        val end = frame.currentWordEnd.coerceIn(start, frame.displayText.length)
        return buildAnnotatedString {
            append(frame.displayText.substring(0, start))
            withStyle(SpanStyle(color = currentWordColor)) {
                append(frame.displayText.substring(start, end))
            }
            append(frame.displayText.substring(end))
        }
    }
}
