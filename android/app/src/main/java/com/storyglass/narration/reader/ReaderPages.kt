package com.storyglass.narration.reader

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import com.storyglass.narration.importer.CanonicalItalicSpan
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import com.storyglass.narration.core.WordRange
import kotlin.math.abs
import kotlinx.coroutines.launch

/** Screen pages are local ranges in canonical UTF-16, unrelated to printed or estimated page numbers. */
internal data class ReaderLeaf(val start: Int, val end: Int)

/** Measure a bounded neighborhood on demand. Remember just boundaries so reversing a
 * turn restores exactly the same layout, even after an arbitrary jump into a book. */
internal class ReaderPages(
    private val text: String,
    initial: Int,
    private val fit: (window: String, backwards: Boolean, base: Int) -> Int
) {
    private val past = ArrayDeque<ReaderLeaf>()
    private val future = ArrayDeque<ReaderLeaf>()
    var page by mutableStateOf(at(initial))
        private set

    fun turn(forward: Boolean): Boolean {
        val source = if (forward) future else past
        val destination = if (forward) past else future
        val target = source.removeLastOrNull() ?: if (forward) after(page.end) else before(page.start)
        if (target == null) return false
        if (destination.size == 256) destination.removeFirst()
        destination.addLast(page)
        page = target
        return true
    }

    fun seek(offset: Int, follow: Boolean = false) {
        if (offset in page.start until page.end || (page.end == text.length && offset >= page.end)) return
        if (follow && offset >= page.end && offset - page.end < 128 && turn(true) && offset < page.end) return
        past.clear()
        future.clear()
        page = at(offset)
    }

    private fun at(offset: Int): ReaderLeaf {
        val point = ReaderTextSelectionMath.snapToCodePoint(text, offset)
        val start = if (point < text.length) CanonicalWordIndex.startAt(text, point) ?: point else point
        return after(start) ?: before(text.length) ?: ReaderLeaf(0, 0)
    }

    private fun after(offset: Int): ReaderLeaf? {
        var start = offset
        while (start < text.length && text[start].isWhitespace()) start++
        if (start == text.length) return null
        val limit = ReaderTextSelectionMath.snapToCodePoint(text, minOf(text.length, start + WINDOW))
        var end = start + fit(text.substring(start, limit), false, start).coerceIn(1, limit - start)
        if (end == limit && end < text.length && !text[end].isWhitespace()) {
            // An unusually large screen may fit the entire measurement window.
            // Stop at the preceding break unless one token fills the window.
            var boundary = end
            while (boundary > start && !text[boundary - 1].isWhitespace()) boundary--
            if (boundary > start) end = boundary
        }
        return ReaderLeaf(start, ReaderTextSelectionMath.snapToCodePoint(text, end, forward = true))
    }

    private fun before(offset: Int): ReaderLeaf? {
        var end = offset
        while (end > 0 && text[end - 1].isWhitespace()) end--
        if (end == 0) return null
        val base = ReaderTextSelectionMath.snapToCodePoint(text, (end - WINDOW).coerceAtLeast(0))
        var first = base + fit(text.substring(base, end), true, base).coerceIn(0, end - base - 1)
        if (first == base && base > 0 && !text[base - 1].isWhitespace()) {
            var boundary = base
            while (boundary < end && !text[boundary].isWhitespace()) boundary++
            while (boundary < end && text[boundary].isWhitespace()) boundary++
            if (boundary < end) first = boundary
        }
        return ReaderLeaf(ReaderTextSelectionMath.snapToCodePoint(text, first), end)
    }

    private companion object { const val WINDOW = 4096 }
}

@Composable
internal fun PagedTextViewport(
    text: String, highlight: WordRange?, offset: Int, initialOffset: Int, playing: Boolean,
    scale: Int, follow: ReaderFollowController, recenter: Int, foreground: Boolean,
    onPinch: (Float, Int, Boolean) -> Unit, onDoubleTap: () -> Unit, onNarrate: (Int) -> Unit,
    onTurn: (Int) -> Unit, onPosition: (Int) -> Unit, onExplore: (Int) -> Unit,
    onCopy: (Int, Int) -> Unit, onWeb: (Int, Int) -> Unit, onWikipedia: (Int, Int) -> Unit,
    modifier: Modifier = Modifier, italicSpans: List<CanonicalItalicSpan> = emptyList()
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val accessibility = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    }
    val slide = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer(cacheSize = 2)
    val style = LocalTextStyle.current.merge(TextStyle(
        fontSize = (18f * scale / 100f).sp, lineHeight = (27f * scale / 100f).sp
    ))
    val selection = remember(text) { ReaderTextSelectionState() }
    var anchor by remember(text) { mutableIntStateOf(initialOffset) }
    var handled by remember(text) { mutableIntStateOf(recenter) }
    BackHandler(selection.selection != null) { selection.clear() }

    BoxWithConstraints(modifier.fillMaxSize().padding(ReaderViewportInsets.horizontal, ReaderViewportInsets.vertical)) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (width <= 0 || height <= 0) return@BoxWithConstraints
        val pages = remember(text, width, height, style, density, measurer, italicSpans) {
            ReaderPages(text, anchor) { window, backwards, base ->
                // Forward turns need only one more line than the screen can display.
                val maxLines = if (backwards) Int.MAX_VALUE else
                    (height / with(density) { style.lineHeight.toPx() }).toInt() + 3
                val result = measurer.measure(readerStyledText(window, base, italicSpans), style,
                    maxLines = maxLines, constraints = Constraints(maxWidth = width))
                val last = result.lineCount - 1
                if (backwards) {
                    var line = last
                    while (line > 0 && result.getLineBottom(last) - result.getLineTop(line - 1) <= height) line--
                    result.getLineStart(line)
                } else {
                    var line = 0
                    while (line < last && result.getLineBottom(line + 1) <= height) line++
                    result.getLineEnd(line)
                }
            }
        }
        val page = pages.page
        LaunchedEffect(pages, page) {
            anchor = page.start
            onPosition(page.start)
            onExplore(page.end)
        }
        LaunchedEffect(pages, recenter, offset, highlight?.start, playing, foreground, follow.suspended) {
            if (!foreground) {
                selection.clear()
            } else if (recenter != handled) {
                selection.clear()
                handled = recenter
                pages.seek(highlight?.start ?: offset)
            } else if (!follow.suspended && selection.selection == null) {
                // After a cold start the saved offset can be the space just after the
                // paused word. Its highlight can arrive after the page was laid out.
                if (playing) pages.seek(highlight?.start ?: offset, follow = true)
                else if (highlight != null) pages.seek(highlight.start)
            }
        }
        val turn by rememberUpdatedState<(Boolean) -> Boolean> { forward ->
            if (selection.selection != null) {
                selection.clear()
                false
            } else if (pages.turn(forward)) {
                follow.onUserScroll()
                anchor = pages.page.start
                onTurn(anchor)
                scope.launch {
                    slide.snapTo(if (forward) 0.12f else -0.12f)
                    slide.animateTo(0f, tween(125))
                }
                true
            } else false
        }
        val pinch by rememberUpdatedState(onPinch)
        val ask by rememberUpdatedState(onDoubleTap)
        val body = remember(text, page) {
            val raw = text.substring(page.start, page.end).trimEnd()
            CanonicalParagraph(page.start, page.start + raw.length, raw)
        }
        val display = remember(body, italicSpans) { readerStyledText(body.text, body.start, italicSpans) }
        val layouts = remember(page) { mutableStateMapOf<Int, TextLayoutResult>() }
        val list = remember(pages) { LazyListState() }
        val currentHighlight = rememberUpdatedState(highlight)
        LazyColumn(
            state = list, userScrollEnabled = false,
            modifier = Modifier.fillMaxSize().testTag("reader-pages")
                .semantics { customActions = listOf(
                    CustomAccessibilityAction("Previous page") { turn(false) },
                    CustomAccessibilityAction("Next page") { turn(true) }
                ) }
                .pointerInput(pages, accessibility.isTouchExplorationEnabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (accessibility.isTouchExplorationEnabled) return@awaitEachGesture
                        var multi = false
                        var zoom = 1f
                        var delta = Offset.Zero
                        val initialSelection = selection.selection
                        var blocked = initialSelection != null
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.size > 1) {
                                multi = true
                                zoom *= event.calculateZoom()
                            }
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (!multi && change != null) {
                                delta = change.position - down.position
                                if (change.pressed && change.isConsumed) blocked = true
                                if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) blocked = true
                                if (abs(delta.x) > viewConfiguration.touchSlop && !blocked) change.consume()
                            }
                        } while (event.changes.any { it.pressed })
                        if (multi) pinch(zoom, 2, false)
                        else if (initialSelection != null && !down.isConsumed && delta.getDistance() <= viewConfiguration.touchSlop) {
                            selection.clear()
                        } else if (!blocked && abs(delta.x) >= maxOf(viewConfiguration.touchSlop * 2, width * 0.12f)
                            && abs(delta.x) > 1.4f * abs(delta.y)) turn(delta.x < 0)
                    }
                }
        ) {
            item(key = page.start) {
                Text(
                    display,
                    style = style, color = MaterialTheme.colorScheme.onBackground,
                    onTextLayout = { layouts[body.start] = it },
                    modifier = Modifier.testTag("reader-page-text")
                        .graphicsLayer { translationX = size.width * slide.value }
                        // Word ticks repaint a cached layout. No page-wide relayout per word.
                        .readerMarks(body.start, { layouts[body.start] }, { currentHighlight.value }, { selection.selection })
                        .pointerInput(body, accessibility.isTouchExplorationEnabled) {
                        if (accessibility.isTouchExplorationEnabled) return@pointerInput
                        detectTapGestures(
                            onDoubleTap = { ask() },
                            onTap = { selection.clear() },
                            onLongPress = { position ->
                                val layout = layouts[body.start] ?: return@detectTapGestures
                                ReaderTextSelectionMath.wordAtTouch(body, layout.getOffsetForPosition(position))?.let {
                                    follow.onUserScroll()
                                    selection.select(it)
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                        )
                    }
                )
            }
        }
        fun finish(action: (Int, Int) -> Unit) {
            val span = selection.selection ?: return
            selection.clear()
            action(span.startUtf16, span.endUtf16)
        }
        ReaderSelectionOverlay(selection, text, listOf(body), layouts, list, Offset.Zero, {},
            onCopy = { finish(onCopy) }, onNarrate = { finish { start, _ -> onNarrate(start) } },
            onLookUp = { finish(onWeb) }, onWikipedia = { finish(onWikipedia) }, edgeScroll = false)
    }
}

// Measure and draw the same clipped spans. Selection and audio keep canonical UTF-16 coordinates.
internal fun readerStyledText(raw: String, base: Int, spans: List<CanonicalItalicSpan>): AnnotatedString {
    val display = ReaderTimeUnits.display(raw)
    if (spans.isEmpty() || display.length != raw.length) return AnnotatedString(display)
    val result = AnnotatedString.Builder(display)
    var i = spans.binarySearch { if (it.endExclusive <= base) -1 else 1 }.inv()
    while (i < spans.size) {
        val span = spans[i++]
        if (span.start >= base + raw.length) break
        val start = maxOf(0, span.start - base)
        val end = minOf(raw.length, span.endExclusive - base)
        if (start < end) result.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, end)
    }
    return result.toAnnotatedString()
}
