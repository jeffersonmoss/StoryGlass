package com.storyglass.narration.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.textSelectionRange
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import com.storyglass.narration.core.WordRange

internal fun readerHighlightStyle(background: Color, foreground: Color) =
    SpanStyle(background = background, color = foreground)

/** Read the moving ranges only while painting. Even a color-only text span can
 * change shaping at a run boundary. Use the same layout for paint and hit tests. */
@Composable
internal fun Modifier.readerMarks(
    base: Int,
    layout: () -> TextLayoutResult?,
    highlight: () -> WordRange?,
    selection: () -> ReaderTextSelection?,
    paint: SpanStyle = readerHighlightStyle(
        MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer
    )
): Modifier {
    val selected = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
    return semantics {
        val range = selection() ?: return@semantics
        val length = layout()?.layoutInput?.text?.length ?: return@semantics
        val from = maxOf(0, range.startUtf16 - base)
        val until = minOf(length, range.endUtf16 - base)
        if (from < until) textSelectionRange = TextRange(from, until)
    }.drawWithContent {
        drawContent()
        val measured = layout() ?: return@drawWithContent
        val length = measured.layoutInput.text.length
        fun path(start: Int, end: Int): androidx.compose.ui.graphics.Path? {
            val from = maxOf(start - base, 0)
            val until = minOf(end - base, length)
            return if (from < until) measured.getPathForRange(from, until) else null
        }
        highlight()?.let { word ->
            path(word.start, word.endExclusive)?.let { area ->
                drawPath(area, paint.background)
                clipPath(area) { drawText(measured, color = paint.color) }
            }
        }
        selection()?.let { range ->
            path(range.startUtf16, range.endUtf16)?.let { drawPath(it, selected) }
        }
    }
}
