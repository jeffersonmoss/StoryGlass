package com.storyglass.narration.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyglass.narration.core.WordRange
import com.storyglass.narration.ui.theme.StoryGlassTheme
import com.storyglass.narration.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GeneratedReaderHighlightMetricsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun movingNarrationHighlightCannotChangeLineWrappingOrGlyphBounds() {
        val text = "The highlighted word threshold should remain on exactly the same line while narration advances."
        val start = text.indexOf("threshold")
        val word = mutableStateOf(WordRange(start, start + "threshold".length))
        var plain: TextLayoutResult? = null
        val highlighted = mutableStateOf<TextLayoutResult?>(null)
        compose.setContent {
            StoryGlassTheme(ThemeMode.LIGHT) {
                val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 27.sp)
                Column {
                    Text(text, style = style, modifier = Modifier.width(190.dp), onTextLayout = { plain = it })
                    Text(
                        text, style = style,
                        modifier = Modifier.width(190.dp).testTag("marked").readerMarks(
                            0, { highlighted.value }, { word.value }, { null },
                            readerHighlightStyle(Color.Yellow, Color.Black)
                        ),
                        onTextLayout = { highlighted.value = it }
                    )
                }
            }
        }
        compose.waitUntil(10_000) { plain != null && highlighted.value != null }
        val before = requireNotNull(plain)
        fun checkLayoutAndPaint() {
            val pixels = compose.onNodeWithTag("marked").captureToImage().toPixelMap()
            val after = requireNotNull(highlighted.value)
            assertEquals(before.size, after.size)
            assertEquals(before.lineCount, after.lineCount)
            repeat(before.lineCount) { line ->
                assertEquals(before.getLineStart(line), after.getLineStart(line))
                assertEquals(before.getLineEnd(line, visibleEnd = false), after.getLineEnd(line, visibleEnd = false))
            }
            repeat(text.length) { offset ->
                assertEquals(before.getBoundingBox(offset), after.getBoundingBox(offset))
            }
            fun hasPaint(offset: Int): Boolean {
                val box = after.getBoundingBox(offset)
                val x = box.center.x.toInt()
                return ((box.top.toInt() + 1) until box.bottom.toInt()).any { y ->
                    val pixel = pixels[x, y]
                    pixel.red > 0.95f && pixel.green > 0.95f && pixel.blue < 0.05f
                }
            }
            assertTrue(hasPaint(word.value.start))
            assertTrue(!hasPaint(if (word.value.start == 0) start else 0))
        }

        checkLayoutAndPaint()
        compose.runOnIdle { word.value = WordRange(0, 3) }
        compose.waitForIdle()
        checkLayoutAndPaint()
    }
}
