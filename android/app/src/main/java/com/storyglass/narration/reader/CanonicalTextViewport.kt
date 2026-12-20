package com.storyglass.narration.reader

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyglass.narration.core.WordRange
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs
import kotlin.math.roundToInt

/** Insets between the viewport box and the lazy list's content; selection geometry shares them. */
internal object ReaderViewportInsets {
    val horizontal = 20.dp
    val vertical = 12.dp
}

object CanonicalViewportMath {
    fun targetScrollOffset(viewportHeightPx: Int): Int =
        -(viewportHeightPx.coerceAtLeast(0) * ReaderFollowController.TARGET_FRACTION).roundToInt()

    fun visibleFraction(itemOffset: Int, viewportStart: Int, viewportHeightPx: Int): Float? =
        viewportHeightPx.takeIf { it > 0 }?.let { (itemOffset - viewportStart).toFloat() / it }

    fun wordVisibleFraction(
        itemOffset: Int,
        viewportStart: Int,
        viewportHeightPx: Int,
        wordTopPx: Float,
        wordBottomPx: Float
    ): Float? = viewportHeightPx.takeIf { it > 0 }?.let {
        (itemOffset - viewportStart + (wordTopPx + wordBottomPx) / 2f) / it
    }

    fun targetWordScrollDelta(
        itemOffset: Int,
        viewportStart: Int,
        viewportHeightPx: Int,
        wordTopPx: Float,
        wordBottomPx: Float
    ): Float = itemOffset - viewportStart + (wordTopPx + wordBottomPx) / 2f -
        viewportHeightPx * ReaderFollowController.TARGET_FRACTION

    fun isFinishedFraction(fraction: Float): Boolean =
        fraction in ReaderFollowController.FINISH_LOWER_FRACTION..ReaderFollowController.FINISH_UPPER_FRACTION

    /** Returns the first line wholly inside the viewport. */
    fun firstFullyVisibleLineOffset(
        layout: TextLayoutResult,
        itemOffset: Int,
        viewportStart: Int,
        viewportEnd: Int
    ): Int? {
        if (layout.lineCount == 0 || viewportEnd <= viewportStart) return null
        val localStart = viewportStart - itemOffset
        val localEnd = viewportEnd - itemOffset
        for (line in 0 until layout.lineCount) {
            val top = layout.getLineTop(line)
            val bottom = layout.getLineBottom(line)
            if (top >= localStart && bottom <= localEnd) {
                return layout.getLineStart(line)
            }
        }
        return null
    }

    fun firstVisibleLineOffset(
        layout: TextLayoutResult,
        itemOffset: Int,
        viewportStart: Int,
        viewportEnd: Int
    ): Int? {
        if (layout.lineCount == 0 || viewportEnd <= viewportStart) return null
        val localStart = viewportStart - itemOffset
        val localEnd = viewportEnd - itemOffset
        return (0 until layout.lineCount).firstOrNull { line ->
            layout.getLineBottom(line) > localStart && layout.getLineTop(line) < localEnd
        }?.let(layout::getLineStart)
    }

    fun hasManualMovement(start: Pair<Int, Int>?, current: Pair<Int, Int>): Boolean =
        start != null && start != current

    fun isAtEndOfBook(
        lastVisibleIndex: Int?, lastParagraphIndex: Int,
        lastItemOffset: Int?, lastItemSize: Int, viewportEnd: Int
    ): Boolean = lastVisibleIndex == lastParagraphIndex &&
        lastItemOffset != null && lastItemOffset + lastItemSize <= viewportEnd

    /** A final paragraph may omit a trailing delimiter; whitespace after it is still book end. */
    fun windowReachesBookEnd(canonicalText: String, lastParagraphEnd: Int): Boolean {
        val start = lastParagraphEnd.coerceIn(0, canonicalText.length)
        for (index in start until canonicalText.length) {
            if (!canonicalText[index].isWhitespace()) return false
        }
        return true
    }

    fun localWordBounds(text: String, utf16Offset: Int): LocalWordBounds? {
        val start = CanonicalWordIndex.startAt(text, utf16Offset) ?: return null
        val endExclusive = CanonicalWordIndex.endFromStart(text, start)
        return LocalWordBounds(start, endExclusive).takeIf { it.endExclusive > it.start }
    }
}

data class LocalWordBounds(val start: Int, val endExclusive: Int)

@Composable
fun CanonicalTextViewport(
    canonicalText: String,
    highlight: WordRange?,
    currentOffset: Int,
    playing: Boolean,
    textScalePercent: Int,
    followController: ReaderFollowController,
    recenterToken: Int,
    foreground: Boolean,
    onPinch: (Float, Int, Boolean) -> Unit,
    onDoubleTap: () -> Unit,
    onWordLongPress: (Int) -> Unit,
    onManualReadingPosition: (Int) -> Unit = {},
    onVisibleReadingPosition: (Int) -> Unit = {},
    manualNavigationToken: Int = 0,
    preparedParagraphs: List<CanonicalParagraph>? = null,
    initialViewportAnchor: ReaderViewportAnchor? = null,
    onViewportAnchorChange: (ReaderViewportAnchor) -> Unit = {},
    onExploredPosition: (Int) -> Unit = {},
    onViewportPosition: (Int) -> Unit = {},
    onScrubStart: (Int) -> Unit = {},
    onScrubFinished: (Int) -> Unit = {},
    scrollbarVisible: Boolean = false,
    onCopySelection: (start: Int, endExclusive: Int) -> Unit = { _, _ -> },
    paged: Boolean = false,
    onWikipediaSelection: (start: Int, endExclusive: Int) -> Unit = { _, _ -> },
    onLookupSelection: (start: Int, endExclusive: Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    italicSpans: List<com.storyglass.narration.importer.CanonicalItalicSpan> = emptyList()
) {
    if (paged) {
        PagedTextViewport(
            canonicalText, highlight, currentOffset, initialViewportAnchor?.visibleCanonicalOffset ?: currentOffset,
            playing, textScalePercent, followController, recenterToken, foreground,
            onPinch, onDoubleTap, onWordLongPress,
            onTurn = { onVisibleReadingPosition(it); onManualReadingPosition(it) },
            onPosition = { value ->
                onViewportPosition(value)
                // Zero width asks Scroll to reflow at the canonical line instead of restoring old pixels.
                onViewportAnchorChange(ReaderViewportAnchor(
                    value, 0, value, 0f, 0, textScalePercent, 1f, 1f, followController.suspended
                ))
            },
            onExplore = onExploredPosition, onCopy = onCopySelection, onWeb = onLookupSelection,
            onWikipedia = onWikipediaSelection, modifier = modifier, italicSpans = italicSpans
        )
        return
    }
    val currentOnWordLongPress = rememberCurrentWordLongPressCallback(onWordLongPress)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val paragraphs = remember(canonicalText, preparedParagraphs) {
        preparedParagraphs ?: CanonicalParagraphs.from(canonicalText)
    }
    // Store canonical keys, not a LazyColumn index: the initial window and the
    // full book have different indices, including after Activity recreation.
    val initialParagraphIndex = CanonicalParagraphs.indexFor(
        paragraphs, initialViewportAnchor?.paragraphStart ?: currentOffset
    )
    val listState = remember(canonicalText) {
        LazyListState(initialParagraphIndex, initialViewportAnchor?.paragraphScrollOffsetPx ?: 0)
    }
    val layouts = remember(canonicalText) { mutableStateMapOf<Int, TextLayoutResult>() }
    var viewportWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var lastViewportAnchor by remember(canonicalText) { mutableStateOf(initialViewportAnchor) }
    var positionInitialized by remember(canonicalText) { mutableStateOf(false) }
    var appliedWidth by remember(canonicalText) { mutableIntStateOf(0) }
    var appliedScale by remember(canonicalText) { mutableIntStateOf(textScalePercent) }
    var appliedDensity by remember(canonicalText) { mutableStateOf(density) }
    var handledRecenterToken by remember { mutableIntStateOf(if (initialViewportAnchor != null) recenterToken else 0) }
    var programmaticScrollCount by remember(canonicalText) { mutableIntStateOf(0) }
    val isProgrammaticScroll by remember(canonicalText) { derivedStateOf { programmaticScrollCount > 0 } }
    var manualScrollPending by remember(canonicalText) { mutableStateOf(false) }
    var manualScrollStart by remember(canonicalText) { mutableStateOf<Pair<Int, Int>?>(null) }
    var scrubJob by remember(canonicalText) { mutableStateOf<Job?>(null) }
    val scrubScope = rememberCoroutineScope()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    val context = LocalContext.current
    val accessibility = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    }
    val currentWord = rememberUpdatedState(highlight)
    val currentOnManualReadingPosition by rememberUpdatedState(onManualReadingPosition)
    val currentOnVisibleReadingPosition by rememberUpdatedState(onVisibleReadingPosition)
    val currentOnViewportAnchorChange by rememberUpdatedState(onViewportAnchorChange)
    val currentOnExploredPosition by rememberUpdatedState(onExploredPosition)
    val currentOnViewportPosition by rememberUpdatedState(onViewportPosition)
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrubFinished by rememberUpdatedState(onScrubFinished)
    val currentParagraphs by rememberUpdatedState(paragraphs)
    val currentOnCopySelection by rememberUpdatedState(onCopySelection)
    val currentOnLookupSelection by rememberUpdatedState(onLookupSelection)
    val currentPlaying by rememberUpdatedState(playing)
    // One selection per canonical text: a new book or edited text can never inherit offsets.
    val selectionState = remember(canonicalText) { ReaderTextSelectionState() }
    val haptics = LocalHapticFeedback.current
    var positionedParagraphs by remember(canonicalText) { mutableStateOf<List<CanonicalParagraph>?>(null) }

    fun captureViewport(): Int? {
        if (!positionInitialized || isProgrammaticScroll || positionedParagraphs !== currentParagraphs) return null
        return viewportAnchor(
            currentParagraphs, layouts, listState, viewportWidth, textScalePercent,
            density.density, density.fontScale, followController.suspended
        )?.let { anchor ->
            lastViewportAnchor = anchor
            currentOnViewportAnchorChange(anchor)
            currentOnViewportPosition(anchor.visibleCanonicalOffset)
            anchor.visibleCanonicalOffset
        }
    }
    val currentCaptureViewport by rememberUpdatedState(::captureViewport)

    fun exploredPosition(): Int? = deepestVisibleCanonicalOffset(
        paragraphs, layouts, listState, canonicalText.length
    )
    val currentExploredPosition by rememberUpdatedState(::exploredPosition)

    LaunchedEffect(listState, paragraphs, canonicalText.length) {
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()
            Triple(
                positionInitialized && !isProgrammaticScroll && positionedParagraphs === paragraphs,
                lastVisible?.let { it.key to it.offset },
                listState.firstVisibleItemScrollOffset
            )
        }.distinctUntilChanged().collect {
            if (it.first) currentExploredPosition()?.let(currentOnExploredPosition)
        }
    }

    fun markManualScroll(start: Pair<Int, Int>? = null) {
        if (!manualScrollPending) {
            manualScrollStart = start ?: (listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
        }
        manualScrollPending = true
        positionInitialized = true
        followController.onUserScroll()
    }

    suspend fun programmaticScroll(block: suspend () -> Unit) {
        programmaticScrollCount++
        manualScrollPending = false
        try { block() } finally { programmaticScrollCount-- }
    }

    // Explicit navigation or recentering and backgrounding drop the selection, so no handle or
    // menu action can outlive the place it was made.
    LaunchedEffect(manualNavigationToken, recenterToken) { selectionState.clear() }
    LaunchedEffect(foreground) { if (!foreground) selectionState.clear() }
    BackHandler(enabled = selectionState.selection != null) { selectionState.clear() }

    LaunchedEffect(manualNavigationToken) {
        if (manualNavigationToken > 0) programmaticScroll {
            manualScrollStart = null
            listState.stopScroll()
        }
    }
    LaunchedEffect(listState, dragged, playing, manualNavigationToken, paragraphs) {
        snapshotFlow { (listState.isScrollInProgress || dragged) to manualScrollPending }
            .distinctUntilChanged()
            .collectLatest { (scrolling, _) ->
                if (scrolling) {
                    if (!isProgrammaticScroll) {
                        if (!manualScrollPending) {
                            manualScrollStart = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                        }
                        // A real reader gesture owns the viewport. Do not let
                        // an initial/reflow restore run after the gesture.
                        positionInitialized = true
                        manualScrollPending = true
                        followController.onUserScroll(playing)
                        while (listState.isScrollInProgress || dragged) {
                            delay(2_000L)
                            if (!isProgrammaticScroll) saveManualPositionIfMoved(
                                paragraphs, layouts, listState, manualScrollStart,
                                canonicalText, currentOnManualReadingPosition
                            )
                        }
                    }
                } else if (manualScrollPending && !isProgrammaticScroll) {
                    // Let fling/accessibility settling finish before sampling
                    // the first fully visible line for durable reading position.
                    delay(MANUAL_POSITION_SETTLE_DELAY_MS)
                    if (!listState.isScrollInProgress && !dragged && !isProgrammaticScroll) {
                        saveManualPositionIfMoved(
                            paragraphs, layouts, listState, manualScrollStart, canonicalText, currentOnManualReadingPosition
                        )
                        manualScrollPending = false
                        manualScrollStart = null
                    }
                }
            }
    }
    LaunchedEffect(foreground) {
        if (!foreground && manualScrollPending && !isProgrammaticScroll) {
            saveManualPositionIfMoved(
                paragraphs, layouts, listState, manualScrollStart, canonicalText, currentOnManualReadingPosition
            )
            manualScrollPending = false
            manualScrollStart = null
        }
    }
    LaunchedEffect(listState, canonicalText, paragraphs) {
        var lastEmittedOffset: Int? = null
        snapshotFlow { Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, manualScrollPending) }
            .distinctUntilChanged()
            .collect { _ ->
                if (!manualScrollPending) {
                    lastEmittedOffset = null
                    return@collect
                }
                if (isProgrammaticScroll) return@collect
                manualReadingPosition(
                    paragraphs, layouts, listState, manualScrollStart, canonicalText
                )?.takeUnless { it == lastEmittedOffset }?.let { offset ->
                    lastEmittedOffset = offset
                    currentOnVisibleReadingPosition(offset)
                }
            }
    }
    // Lifecycle callbacks must observe the actual lifecycle, rather than a
    // non-observable currentState read. Save the viewport even without a gesture.
    DisposableEffect(listState, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                currentCaptureViewport()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            currentCaptureViewport()
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (manualScrollPending && !isProgrammaticScroll) saveManualPositionIfMoved(
                currentParagraphs, layouts, listState, manualScrollStart,
                canonicalText, currentOnManualReadingPosition
            )
        }
    }
    LaunchedEffect(listState, paragraphs, positionInitialized, textScalePercent, viewportWidth) {
        snapshotFlow {
            Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, followController.suspended)
        }.collectLatest {
            // Keep the latest geometry available for reflow; persist after the
            // current layout/gesture settles and synchronously on lifecycle exit.
            delay(MANUAL_POSITION_SETTLE_DELAY_MS)
            currentCaptureViewport()
        }
    }
    LaunchedEffect(
        highlight?.start, highlight?.endExclusive, currentOffset, playing, foreground,
        dragged, recenterToken, viewportWidth, textScalePercent, density, paragraphs
    ) {
        val activeHighlight = highlight
        val offset = activeHighlight?.start ?: currentOffset
        val index = CanonicalParagraphs.indexFor(paragraphs, offset)
        val paragraph = paragraphs.getOrNull(index) ?: return@LaunchedEffect
        val forceRecenter = recenterToken > handledRecenterToken
        if (viewportWidth == 0 || (forceRecenter && !foreground)) return@LaunchedEffect
        val reflow = appliedWidth != viewportWidth || appliedScale != textScalePercent || appliedDensity != density
        // The startup window can be replaced before its first positioning
        // coroutine completes. Re-map by canonical anchor, never by old index.
        if (!positionInitialized || positionedParagraphs !== paragraphs || reflow || forceRecenter) {
            val anchor = lastViewportAnchor.takeUnless { forceRecenter }
            programmaticScroll {
                if (anchor != null) {
                    val sameLayout = anchor.viewportWidthPx == viewportWidth &&
                        anchor.textScalePercent == textScalePercent &&
                        anchor.density == density.density && anchor.fontScale == density.fontScale
                    val restoreOffset = if (sameLayout) anchor.paragraphStart else anchor.visibleCanonicalOffset
                    val restoreIndex = CanonicalParagraphs.indexFor(paragraphs, restoreOffset)
                    listState.scrollToItem(restoreIndex, if (sameLayout) anchor.paragraphScrollOffsetPx else 0)
                    withFrameNanos { }
                    if (!sameLayout) {
                        val restoreParagraph = paragraphs.getOrNull(restoreIndex)
                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == restoreParagraph?.start }
                        val layout = restoreParagraph?.let { layouts[it.start] }
                        if (item != null && layout != null) {
                            val line = layout.getLineForOffset((restoreOffset - restoreParagraph.start).coerceIn(0, restoreParagraph.text.length))
                            val delta = item.offset + layout.getLineTop(line) -
                                listState.layoutInfo.viewportStartOffset - anchor.visibleLineTopPx
                            listState.scrollBy(delta)
                        }
                    }
                } else {
                    listState.scrollToItem(index)
                    withFrameNanos { }
                    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == paragraph.start }
                    val layout = layouts[paragraph.start]
                    if (item != null && layout != null) {
                        val line = layout.getLineForOffset((offset - paragraph.start).coerceIn(0, paragraph.text.length))
                        listState.scrollBy(CanonicalViewportMath.targetWordScrollDelta(
                            item.offset, listState.layoutInfo.viewportStartOffset,
                            listState.layoutInfo.viewportSize.height, layout.getLineTop(line), layout.getLineBottom(line)
                        ))
                    }
                }
            }
            positionInitialized = true
            positionedParagraphs = paragraphs
            appliedWidth = viewportWidth
            appliedScale = textScalePercent
            appliedDensity = density
            currentCaptureViewport()
            // A newer frame may cancel the scroll at any suspension point above.
            if (forceRecenter) handledRecenterToken = recenterToken
            // An existing screen location wins over an initial playback snapshot.
            // A later narration tick or explicit navigation can follow normally.
            return@LaunchedEffect
        }
        if (activeHighlight == null) return@LaunchedEffect
        val localOffset = offset - paragraph.start
        val bounds = CanonicalViewportMath.localWordBounds(paragraph.text, localOffset) ?: return@LaunchedEffect
        if (!foreground || dragged || (!forceRecenter && (!playing || followController.suspended || selectionState.selection != null))) return@LaunchedEffect
        withFrameNanos { }

        fun geometry(): Pair<Float, Float>? {
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
            val layout = layouts[paragraph.start] ?: return null
            val lastOffset = paragraph.text.offsetByCodePoints(bounds.endExclusive, -1)
            val firstBox = layout.getBoundingBox(bounds.start)
            val lastBox = layout.getBoundingBox(lastOffset)
            val fraction = CanonicalViewportMath.wordVisibleFraction(
                item.offset, listState.layoutInfo.viewportStartOffset,
                listState.layoutInfo.viewportSize.height, firstBox.top, lastBox.bottom
            ) ?: return null
            val delta = CanonicalViewportMath.targetWordScrollDelta(
                item.offset, listState.layoutInfo.viewportStartOffset,
                listState.layoutInfo.viewportSize.height, firstBox.top, lastBox.bottom
            )
            return fraction to delta
        }

        var measured = geometry()
        val action = if (forceRecenter) FollowAction.ScrollToCanonical(offset)
            else followController.onNarrationEvent(offset, measured?.first, playing, foreground)
        if (action is FollowAction.ScrollToCanonical) {
            if (measured == null) {
                programmaticScroll {
                    listState.scrollToItem(index)
                    withFrameNanos { }
                }
                if (!foreground || dragged || (!forceRecenter && (!playing || followController.suspended || selectionState.selection != null))) return@LaunchedEffect
                measured = geometry()
            }
            measured?.let { (_, delta) -> programmaticScroll {
                listState.scrollBy(delta)
            }
            }
        }
    }

    // Observe the user's scroll synchronously. A short gesture can begin and
    // end between snapshotFlow emissions, especially during expensive layout.
    val manualScrollObserver = remember(listState, followController) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    markManualScroll()
                }
                return Offset.Zero
            }
        }
    }

    val fullBookParagraphsLoaded = paragraphs.firstOrNull()?.start == 0 &&
        paragraphs.lastOrNull()?.endExclusive?.let { it >= canonicalText.length } == true

    Box(modifier = modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("canonical-viewport").nestedScroll(manualScrollObserver).onSizeChanged { size ->
            if (viewportWidth != 0 && size.width != viewportWidth) currentCaptureViewport()
            viewportWidth = size.width
        }.pointerInput(accessibility.isTouchExplorationEnabled) {
            awaitEachGesture {
                var accumulatedZoom = 1f
                var gestureStart: Offset? = null
                var gestureListStart: Pair<Int, Int>? = null
                var multiTouch = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    if (event.changes.size > 1) multiTouch = true
                    val pointer = event.changes.singleOrNull()
                    if (!multiTouch && pointer != null) {
                        val start = gestureStart
                        if (start == null) {
                            gestureStart = pointer.position
                            gestureListStart = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                        } else {
                            val distance = pointer.position - start
                            if (abs(distance.y) > viewConfiguration.touchSlop && abs(distance.y) > abs(distance.x)) {
                                markManualScroll(gestureListStart)
                            }
                        }
                    }
                    if (event.changes.size >= 2) accumulatedZoom *= event.calculateZoom()
                    val active = event.changes.count { it.pressed }
                    if (active < 2 && accumulatedZoom != 1f) {
                        onPinch(accumulatedZoom, 2, accessibility.isTouchExplorationEnabled)
                        accumulatedZoom = 1f
                    }
                } while (event.changes.any { it.pressed })
            }
        }.padding(horizontal = ReaderViewportInsets.horizontal, vertical = ReaderViewportInsets.vertical)
    ) {
        itemsIndexed(paragraphs, key = { _, paragraph -> paragraph.start }) { _, paragraph ->
            var layout by remember(paragraph.start, paragraph.text) { mutableStateOf<TextLayoutResult?>(null) }
            // Track the LazyColumn's live items, including prefetched ones. While a jump is
            // being measured visibleItemsInfo still describes the old screen. Evicting by
            // that list used to discard the first lines of the destination before recenter.
            DisposableEffect(layouts, paragraph.start, paragraph.text) {
                onDispose {
                    if (layouts[paragraph.start] === layout) layouts.remove(paragraph.start)
                }
            }
            // Display conversion retains UTF-16 indices; selection/copy/narration keep original paragraphs.
            val displayText = remember(paragraph, italicSpans) { readerStyledText(paragraph.text, paragraph.start, italicSpans) }
            val currentLayout by rememberUpdatedState(layout)
            Text(
                text = displayText,
                fontSize = (18f * textScalePercent / 100f).sp,
                lineHeight = (27f * textScalePercent / 100f).sp,
                color = MaterialTheme.colorScheme.onBackground,
                onTextLayout = {
                    layout = it
                    layouts[paragraph.start] = it
                },
                modifier = Modifier
                    .readerMarks(paragraph.start, { layout }, { currentWord.value }, { selectionState.selection })
                    .pointerInput(paragraph.start, paragraph.text, selectionState, followController, accessibility.isTouchExplorationEnabled) {
                    if (!accessibility.isTouchExplorationEnabled) detectTapGestures(
                        onDoubleTap = { currentOnDoubleTap() },
                        onTap = { if (selectionState.selection != null) selectionState.clear() },
                        // Long press only selects; narration starts from the menu's Narrate action.
                        onLongPress = { position ->
                            val local = currentLayout?.getOffsetForPosition(position) ?: return@detectTapGestures
                            ReaderTextSelectionMath.wordAtTouch(paragraph, local)?.let { word ->
                                followController.onUserScroll(currentPlaying)
                                selectionState.select(word)
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                    )
                }.padding(bottom = 16.dp)
            )
        }
    }
    if (fullBookParagraphsLoaded && canonicalText.isNotEmpty()) {
        val viewportOffset = viewportAnchor(
            paragraphs, layouts, listState, viewportWidth, textScalePercent,
            density.density, density.fontScale, followController.suspended
        )?.visibleCanonicalOffset ?: currentOffset
        val visibleSpan = ReaderBookScrollbarMath.canonicalSpan(
            viewportOffset, currentExploredPosition(), canonicalText.length
        )
        ReaderBookScrollbar(
            canonicalLength = canonicalText.length,
            visibleOffset = viewportOffset,
            scrollPosition = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset,
            enabled = scrollbarVisible,
            visibleSpan = visibleSpan,
            onScrubStart = { start ->
                selectionState.clear()
                followController.onUserScroll(playing)
                currentOnScrubStart(start)
            },
            onScrub = { target ->
                currentOnVisibleReadingPosition(target)
                scrubJob?.cancel()
                scrubJob = scrubScope.launch {
                    programmaticScroll {
                        listState.stopScroll()
                        val index = CanonicalParagraphs.indexFor(paragraphs, target)
                        val paragraph = paragraphs.getOrNull(index) ?: return@programmaticScroll
                        listState.scrollToItem(index)
                        withFrameNanos { }
                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == paragraph.start }
                        val layout = layouts[paragraph.start]
                        if (item != null && layout != null) {
                            val line = layout.getLineForOffset((target - paragraph.start).coerceIn(0, paragraph.text.length))
                            listState.scrollBy(
                                item.offset + layout.getLineTop(line) - listState.layoutInfo.viewportStartOffset
                            )
                        }
                    }
                    currentCaptureViewport()
                }
            },
            onScrubFinished = { target ->
                scrubScope.launch {
                    scrubJob?.join()
                    val actualPosition = currentCaptureViewport() ?: target
                    currentOnScrubFinished(actualPosition)
                }
            },
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(16.dp)
        )
    }
    // Each action takes the range, clears the selection, then reports; a failing callback
    // cannot leave handles or the menu behind.
    fun finishSelection(report: (ReaderTextSelection) -> Unit) {
        val selected = selectionState.selection?.let {
            ReaderTextSelectionMath.normalized(it, canonicalText)
        }
        selectionState.clear()
        selected?.let(report)
    }
    ReaderSelectionOverlay(
        state = selectionState,
        canonicalText = canonicalText,
        paragraphs = paragraphs,
        layouts = layouts,
        listState = listState,
        contentOrigin = Offset(
            with(density) { ReaderViewportInsets.horizontal.toPx() },
            with(density) { ReaderViewportInsets.vertical.toPx() }
        ),
        onManualScroll = { markManualScroll() },
        onCopy = { finishSelection { currentOnCopySelection(it.startUtf16, it.endUtf16) } },
        onNarrate = { finishSelection { currentOnWordLongPress(it.startUtf16) } },
        onWikipedia = { finishSelection { onWikipediaSelection(it.startUtf16, it.endUtf16) } },
        onLookUp = { finishSelection { currentOnLookupSelection(it.startUtf16, it.endUtf16) } }
    )
    }
}

internal fun viewportAnchor(
    paragraphs: List<CanonicalParagraph>,
    layouts: Map<Int, TextLayoutResult>,
    listState: LazyListState,
    viewportWidthPx: Int,
    textScalePercent: Int,
    density: Float,
    fontScale: Float,
    followSuspended: Boolean
): ReaderViewportAnchor? {
    val info = listState.layoutInfo
    val firstItem = info.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex } ?: return null
    val restorationParagraphStart = firstItem.key as? Int ?: return null
    if (paragraphs.getOrNull(CanonicalParagraphs.indexFor(paragraphs, restorationParagraphStart))?.start !=
        restorationParagraphStart
    ) return null
    var visibleParagraph: CanonicalParagraph? = null
    var visibleLineOffset: Int? = null
    var visibleLineTopPx: Float? = null
    for (item in info.visibleItemsInfo) {
        val paragraphStart = item.key as? Int ?: continue
        val paragraph = paragraphs.getOrNull(CanonicalParagraphs.indexFor(paragraphs, paragraphStart))
            ?.takeIf { it.start == paragraphStart } ?: continue
        val layout = layouts[paragraphStart] ?: continue
        val localOffset = CanonicalViewportMath.firstVisibleLineOffset(
            layout, item.offset, info.viewportStartOffset, info.viewportEndOffset
        ) ?: continue
        val line = layout.getLineForOffset(localOffset)
        visibleParagraph = paragraph
        visibleLineOffset = localOffset
        visibleLineTopPx = item.offset + layout.getLineTop(line) - info.viewportStartOffset
        break
    }
    val paragraph = visibleParagraph ?: return null
    val localOffset = visibleLineOffset ?: return null
    return ReaderViewportAnchor(
        paragraphStart = restorationParagraphStart,
        paragraphScrollOffsetPx = listState.firstVisibleItemScrollOffset,
        visibleCanonicalOffset = paragraph.start + localOffset,
        visibleLineTopPx = visibleLineTopPx ?: return null,
        viewportWidthPx = viewportWidthPx,
        textScalePercent = textScalePercent,
        density = density,
        fontScale = fontScale,
        followSuspended = followSuspended
    )
}

private fun deepestVisibleCanonicalOffset(
    paragraphs: List<CanonicalParagraph>,
    layouts: Map<Int, TextLayoutResult>,
    listState: LazyListState,
    canonicalLength: Int
): Int? {
    val info = listState.layoutInfo
    val start = info.viewportStartOffset
    val end = info.viewportEndOffset
    var deepest: Int? = null
    for (item in info.visibleItemsInfo) {
        val paragraphStart = item.key as? Int ?: continue
        val paragraph = paragraphs.getOrNull(CanonicalParagraphs.indexFor(paragraphs, paragraphStart))
            ?.takeIf { it.start == paragraphStart } ?: continue
        val layout = layouts[paragraphStart] ?: continue
        val localStart = start - item.offset
        val localEnd = end - item.offset
        val line = (0 until layout.lineCount).lastOrNull { index ->
            layout.getLineBottom(index) > localStart && layout.getLineTop(index) < localEnd
        } ?: continue
        deepest = (paragraph.start + layout.getLineEnd(line, visibleEnd = true))
            .coerceIn(0, canonicalLength)
    }
    if (deepest != null) return deepest
    val anchor = viewportAnchor(
        paragraphs, layouts, listState, 0, 100, 1f, 1f, followSuspended = true
    ) ?: return null
    return anchor.visibleCanonicalOffset.coerceIn(0, canonicalLength)
}

private const val MANUAL_POSITION_SETTLE_DELAY_MS = 150L

private fun saveManualPositionIfMoved(
    paragraphs: List<CanonicalParagraph>,
    layouts: Map<Int, TextLayoutResult>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    start: Pair<Int, Int>?,
    canonicalText: String,
    save: (Int) -> Unit
) {
    manualReadingPosition(paragraphs, layouts, listState, start, canonicalText)?.let(save)
}

private fun manualReadingPosition(
    paragraphs: List<CanonicalParagraph>,
    layouts: Map<Int, TextLayoutResult>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    start: Pair<Int, Int>?,
    canonicalText: String
): Int? {
    val current = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    if (!CanonicalViewportMath.hasManualMovement(start, current)) return null
    val layoutInfo = listState.layoutInfo
    val viewportStart = layoutInfo.viewportStartOffset
    val viewportEnd = layoutInfo.viewportEndOffset
    val lastItem = layoutInfo.visibleItemsInfo.maxByOrNull { it.index }
    if (paragraphs.lastOrNull()?.endExclusive?.let {
            CanonicalViewportMath.windowReachesBookEnd(canonicalText, it)
        } == true &&
        CanonicalViewportMath.isAtEndOfBook(
            lastItem?.index, paragraphs.lastIndex, lastItem?.offset, lastItem?.size ?: 0, viewportEnd
        )) {
        return canonicalText.length
    }
    val firstFullyVisible = layoutInfo.visibleItemsInfo.asSequence()
        .sortedBy { it.offset }
        .mapNotNull { item ->
            val paragraph = paragraphs.getOrNull(item.index) ?: return@mapNotNull null
            val layout = layouts[paragraph.start] ?: return@mapNotNull null
            CanonicalViewportMath.firstFullyVisibleLineOffset(
                layout, item.offset, viewportStart, viewportEnd
            )?.let { paragraph.start + it }
        }
        .firstOrNull()
    val fallback = firstFullyVisible ?: layoutInfo.visibleItemsInfo.asSequence()
        .sortedBy { it.offset }
        .mapNotNull { item ->
            val paragraph = paragraphs.getOrNull(item.index) ?: return@mapNotNull null
            val layout = layouts[paragraph.start] ?: return@mapNotNull null
            CanonicalViewportMath.firstVisibleLineOffset(
                layout, item.offset, viewportStart, viewportEnd
            )?.let { paragraph.start + it }
        }
        .firstOrNull()
    return fallback
}

@Composable
internal fun rememberCurrentWordLongPressCallback(onWordLongPress: (Int) -> Unit): (Int) -> Unit {
    val currentCallback by rememberUpdatedState(onWordLongPress)
    return remember { { offset -> currentCallback(offset) } }
}
