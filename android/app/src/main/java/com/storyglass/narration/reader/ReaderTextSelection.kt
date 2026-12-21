package com.storyglass.narration.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.ResolvedTextDirection
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

/** A non-empty half-open canonical range, in UTF-16 code units. */
internal data class ReaderTextSelection(val startUtf16: Int, val endUtf16: Int) {
    init { require(startUtf16 >= 0 && endUtf16 > startUtf16) }
}

internal enum class ReaderSelectionHandle { Start, End }

/** Handle position in the overlay's own pixel space; the handle hangs below [bottom]. */
internal data class ReaderSelectionHandleAnchor(val x: Float, val top: Float, val bottom: Float)

internal object ReaderTextSelectionTags {
    const val MENU = "reader-selection-menu"
    const val COPY = "reader-selection-copy"
    const val NARRATE = "reader-selection-narrate"
    const val LOOK_UP = "reader-selection-look-up"
    const val START_HANDLE = "reader-selection-start-handle"
    const val END_HANDLE = "reader-selection-end-handle"
}

/** Pure selection arithmetic. Everything is canonical text offsets or capped pixel coordinates. */
internal object ReaderTextSelectionMath {
    const val MAX_COORDINATE_PX = 100_000f

    fun safeCoordinate(value: Float): Float =
        if (value.isNaN()) 0f else value.coerceIn(-MAX_COORDINATE_PX, MAX_COORDINATE_PX)

    fun safePoint(point: Offset): Offset = Offset(safeCoordinate(point.x), safeCoordinate(point.y))

    /** Moves an offset that splits a surrogate pair to the pair's start, or end when [forward]. */
    fun snapToCodePoint(text: String, offset: Int, forward: Boolean = false): Int {
        val bounded = offset.coerceIn(0, text.length)
        val splitsPair = bounded in 1 until text.length &&
            Character.isHighSurrogate(text[bounded - 1]) && Character.isLowSurrogate(text[bounded])
        return if (splitsPair) (if (forward) bounded + 1 else bounded - 1) else bounded
    }

    // Compose reports a caret. A press on the right half of the last letter
    // can land on the space or punctuation immediately after that word.
    fun wordAtTouch(paragraph: CanonicalParagraph, caret: Int): ReaderTextSelection? {
        val text = paragraph.text
        val at = caret.coerceIn(0, text.length)
        wordAt(paragraph, at)?.let { return it }
        if (at == 0) return null
        val previous = text.offsetByCodePoints(at, -1)
        return wordAt(paragraph, previous) ?: if (previous > 0 && text[previous] in ".,!?;:") {
            wordAt(paragraph, text.offsetByCodePoints(previous, -1))
        } else null
    }

    fun wordAt(paragraph: CanonicalParagraph, localOffset: Int): ReaderTextSelection? =
        CanonicalViewportMath.localWordBounds(paragraph.text, localOffset)?.let {
            ReaderTextSelection(paragraph.start + it.start, paragraph.start + it.endExclusive)
        }

    /** Clamps to the text and to whole code points; null when nothing selectable remains. */
    fun normalized(selection: ReaderTextSelection, text: String): ReaderTextSelection? {
        val start = snapToCodePoint(text, selection.startUtf16)
        val end = snapToCodePoint(text, selection.endUtf16, forward = true)
        return if (end > start) ReaderTextSelection(start, end) else null
    }

    /** The start handle may not pass the last code point of the selection. */
    fun withStart(selection: ReaderTextSelection, requested: Int, text: String): ReaderTextSelection {
        val latest = text.offsetByCodePoints(selection.endUtf16.coerceIn(1, text.length), -1)
        return ReaderTextSelection(snapToCodePoint(text, requested).coerceIn(0, latest), selection.endUtf16)
    }

    /** The end handle may not pass the first code point of the selection. */
    fun withEnd(selection: ReaderTextSelection, requested: Int, text: String): ReaderTextSelection {
        val earliest = text.offsetByCodePoints(selection.startUtf16.coerceIn(0, text.length - 1), 1)
        return ReaderTextSelection(
            selection.startUtf16,
            snapToCodePoint(text, requested, forward = true).coerceIn(earliest, text.length)
        )
    }

    /** Negative scrolls up, positive scrolls down, zero outside the edge zones. */
    fun edgeScrollStepPx(pointY: Float, heightPx: Float, zonePx: Float, maxStepPx: Float): Float {
        if (heightPx <= 0f || zonePx <= 0f) return 0f
        val y = safeCoordinate(pointY)
        val zone = minOf(zonePx, heightPx / 2f)
        return when {
            y < zone -> -maxStepPx * ((zone - y) / zone).coerceIn(0f, 1f)
            y > heightPx - zone -> maxStepPx * ((y - (heightPx - zone)) / zone).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    /** Above the selection start when it fits, else below the end handle, else at the top edge. */
    fun menuTopLeft(
        startTop: Float?, endBottom: Float?, anchorX: Float,
        menuWidth: Float, menuHeight: Float, boxWidth: Float, boxHeight: Float,
        gap: Float, handleReserve: Float
    ): Offset {
        val x = (safeCoordinate(anchorX) - menuWidth / 2f)
            .coerceIn(gap, (boxWidth - menuWidth - gap).coerceAtLeast(gap))
        val above = startTop?.let { it - gap - menuHeight }?.takeIf { it >= 0f }
        val below = endBottom?.let { it + handleReserve + gap }?.takeIf { it + menuHeight <= boxHeight }
        val middle = ((startTop ?: 0f) + (endBottom ?: boxHeight) - menuHeight) / 2f
        val maxY = (boxHeight - menuHeight - gap).coerceAtLeast(0f)
        return Offset(x, safeCoordinate(above ?: below ?: middle).coerceIn(0f, maxY))
    }
}

/** Maps canonical offsets and overlay pixels through the lazily cached paragraph layouts. */
internal object ReaderSelectionGeometry {
    fun anchorFor(
        handle: ReaderSelectionHandle,
        selection: ReaderTextSelection,
        paragraphs: List<CanonicalParagraph>,
        layouts: Map<Int, TextLayoutResult>,
        listState: LazyListState,
        contentOrigin: Offset
    ): ReaderSelectionHandleAnchor? {
        val lookup = if (handle == ReaderSelectionHandle.Start) selection.startUtf16 else selection.endUtf16 - 1
        val paragraph = paragraphs.getOrNull(CanonicalParagraphs.indexFor(paragraphs, lookup)) ?: return null
        val requestedLocal = (if (handle == ReaderSelectionHandle.Start) selection.startUtf16 else selection.endUtf16) -
            paragraph.start
        // Paragraph delimiters remain in canonical text but have no drawn glyphs. An end
        // in that gap anchors at the preceding drawn paragraph end, rather than vanishing.
        val local = if (handle == ReaderSelectionHandle.End) requestedLocal.coerceIn(0, paragraph.text.length)
            else requestedLocal
        if (local !in 0..paragraph.text.length || (handle == ReaderSelectionHandle.End && local == 0)) return null
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == paragraph.start } ?: return null
        val layout = layouts[paragraph.start] ?: return null
        if (layout.layoutInput.text.length != paragraph.text.length) return null
        val itemTop = contentOrigin.y + item.offset
        return if (handle == ReaderSelectionHandle.Start) {
            val rect = layout.getCursorRect(local)
            ReaderSelectionHandleAnchor(contentOrigin.x + rect.left, itemTop + rect.top, itemTop + rect.bottom)
        } else {
            val previous = paragraph.text.offsetByCodePoints(local, -1)
            val box = layout.getBoundingBox(previous)
            val ltr = layout.getBidiRunDirection(previous) == ResolvedTextDirection.Ltr
            ReaderSelectionHandleAnchor(
                contentOrigin.x + if (ltr) box.right else box.left, itemTop + box.top, itemTop + box.bottom
            )
        }
    }

    /** The canonical offset nearest [point]; points outside the list clamp to the first or last visible paragraph. */
    fun canonicalOffsetAt(
        point: Offset,
        paragraphs: List<CanonicalParagraph>,
        layouts: Map<Int, TextLayoutResult>,
        listState: LazyListState,
        contentOrigin: Offset
    ): Int? {
        val items = listState.layoutInfo.visibleItemsInfo
        if (items.isEmpty()) return null
        val safe = ReaderTextSelectionMath.safePoint(point)
        val listX = safe.x - contentOrigin.x
        val listY = safe.y - contentOrigin.y
        val item = items.firstOrNull { listY >= it.offset && listY < it.offset + it.size }
            ?: if (listY < items.first().offset) items.first() else items.last()
        val paragraph = paragraphs.getOrNull(item.index)?.takeIf { it.start == item.key } ?: return null
        val layout = layouts[paragraph.start] ?: return null
        val localY = (listY - item.offset).coerceIn(0f, (layout.size.height - 1).coerceAtLeast(0).toFloat())
        val local = layout.getOffsetForPosition(
            Offset(listX.coerceIn(0f, layout.size.width.toFloat()), localY)
        )
        return paragraph.start + local.coerceIn(0, paragraph.text.length)
    }
}

/** Selection state for one canonical text; recreate it whenever the text changes. */
@Stable
internal class ReaderTextSelectionState {
    var selection by mutableStateOf<ReaderTextSelection?>(null)
        private set
    var draggingHandle by mutableStateOf<ReaderSelectionHandle?>(null)
        private set
    /** The point under the dragged handle's line, in overlay pixels. */
    var dragPoint by mutableStateOf(Offset.Zero)
        private set

    fun select(newSelection: ReaderTextSelection) {
        selection = newSelection
        draggingHandle = null
    }

    fun update(newSelection: ReaderTextSelection) { if (selection != null) selection = newSelection }

    fun clear() {
        selection = null
        draggingHandle = null
    }

    fun beginDrag(handle: ReaderSelectionHandle, point: Offset) {
        if (selection == null) return
        draggingHandle = handle
        dragPoint = ReaderTextSelectionMath.safePoint(point)
    }

    fun dragBy(delta: Offset) {
        if (draggingHandle != null) dragPoint = ReaderTextSelectionMath.safePoint(dragPoint + delta)
    }

    fun endDrag() { draggingHandle = null }
}

private val HandleStemOverlap = 4.dp
private val HandleKnobCenterBelowStem = 10.dp
private val HandleKnobRadius = 7.dp
private val HandleStemInset = 10.dp
private val HandleKnobOutset = 12.dp
private val EdgeScrollZone = 56.dp
private val EdgeScrollMaxStepPerFrame = 12.dp
private val MenuGap = 8.dp

/**
 * Handles and action menu, drawn above the lazy list. Only the visible paragraphs are measured, so
 * handles whose paragraph is off screen are hidden (a dragged handle stays under the finger).
 */
@Composable
internal fun ReaderSelectionOverlay(
    state: ReaderTextSelectionState,
    canonicalText: String,
    paragraphs: List<CanonicalParagraph>,
    layouts: Map<Int, TextLayoutResult>,
    listState: LazyListState,
    contentOrigin: Offset,
    onManualScroll: () -> Unit,
    onCopy: () -> Unit,
    onNarrate: () -> Unit,
    onLookUp: () -> Unit,
    onWikipedia: () -> Unit = {},
    edgeScroll: Boolean = true,
    modifier: Modifier = Modifier
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var boxInWindow by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val safeInsets = SafeInsetsPx(
        safeDrawing.getLeft(density, layoutDirection).toFloat(),
        safeDrawing.getTop(density).toFloat(),
        safeDrawing.getRight(density, layoutDirection).toFloat(),
        safeDrawing.getBottom(density).toFloat()
    )
    val rootView = LocalView.current.rootView
    val rootSize = IntSize(rootView.width, rootView.height)
    // Lookup starts once the selection settles (long press or handle release); a drag cancels it.
    val definition = rememberReaderDefinitionState(
        canonicalText, state.selection?.takeIf { state.draggingHandle == null }
    )
    val currentParagraphs by rememberUpdatedState(paragraphs)
    val currentLayouts by rememberUpdatedState(layouts)
    val currentOrigin by rememberUpdatedState(contentOrigin)
    val currentText by rememberUpdatedState(canonicalText)
    val currentOnManualScroll by rememberUpdatedState(onManualScroll)

    fun applyDrag() {
        val current = state.selection ?: return
        val handle = state.draggingHandle ?: return
        val offset = ReaderSelectionGeometry.canonicalOffsetAt(
            state.dragPoint, currentParagraphs, currentLayouts, listState, currentOrigin
        ) ?: return
        val updated = if (handle == ReaderSelectionHandle.Start) {
            ReaderTextSelectionMath.withStart(current, offset, currentText)
        } else ReaderTextSelectionMath.withEnd(current, offset, currentText)
        if (updated != current) state.update(updated)
    }
    val currentApplyDrag by rememberUpdatedState(::applyDrag)

    val edgeZonePx = with(density) { EdgeScrollZone.toPx() }
    val edgeStepPx = with(density) { EdgeScrollMaxStepPerFrame.toPx() }
    fun edgeStep(): Float {
        val step = ReaderTextSelectionMath.edgeScrollStepPx(
            state.dragPoint.y, size.height.toFloat(), edgeZonePx, edgeStepPx
        )
        if (step < 0f && !listState.canScrollBackward || step > 0f && !listState.canScrollForward) return 0f
        return step
    }

    // Lazy edge scroll: one list scroll per frame while a handle sits in a top or bottom edge zone.
    // Nothing runs when the finger is elsewhere, so the effect never keeps the UI busy.
    LaunchedEffect(state.draggingHandle) {
        if (!edgeScroll || state.draggingHandle == null) return@LaunchedEffect
        while (true) {
            if (edgeStep() == 0f) {
                snapshotFlow { edgeStep() != 0f }.first { it }
                continue
            }
            withFrameNanos { }
            if (state.draggingHandle == null) break
            val step = edgeStep()
            if (step != 0f) {
                currentOnManualScroll()
                listState.scrollBy(step)
                currentApplyDrag()
            }
        }
    }

    Box(
        modifier.fillMaxSize()
            .onSizeChanged { size = it }
            .onGloballyPositioned { boxInWindow = it.positionInWindow() }
            // Traversal order: handles, then the definition card, then the action strip.
            .semantics { isTraversalGroup = true }
    ) {
        val selection = state.selection?.takeIf { it.endUtf16 <= canonicalText.length } ?: return@Box
        val heightPx = size.height.toFloat()
        val dragging = state.draggingHandle
        val startAnchor = ReaderSelectionGeometry.anchorFor(
            ReaderSelectionHandle.Start, selection, paragraphs, layouts, listState, contentOrigin
        )?.takeIf { it.bottom >= 0f && it.top <= heightPx }
        val endAnchor = ReaderSelectionGeometry.anchorFor(
            ReaderSelectionHandle.End, selection, paragraphs, layouts, listState, contentOrigin
        )?.takeIf { it.bottom >= 0f && it.top <= heightPx }

        fun shown(anchor: ReaderSelectionHandleAnchor?, handle: ReaderSelectionHandle) = anchor
            ?: if (dragging == handle) {
                val y = state.dragPoint.y.coerceIn(0f, heightPx)
                ReaderSelectionHandleAnchor(state.dragPoint.x, y, y)
            } else null

        shown(startAnchor, ReaderSelectionHandle.Start)?.let { anchor ->
            ReaderSelectionHandleControl(ReaderSelectionHandle.Start, anchor, state, currentApplyDrag)
        }
        shown(endAnchor, ReaderSelectionHandle.End)?.let { anchor ->
            ReaderSelectionHandleControl(ReaderSelectionHandle.End, anchor, state, currentApplyDrag)
        }

        // Surfaces hide while a handle is dragged or the text is moving, and are placed again on release.
        if (dragging == null && !listState.isScrollInProgress) {
            val unit = density.density
            val handleTopPx = with(density) { HandleStemOverlap.toPx() }
            val handleTargetPx = with(density) { ReaderChromeContract.MIN_TARGET_DP.dp.toPx() }
            val viewport = safeViewport(size, boxInWindow, safeInsets, rootSize)
            // T and B bound the visible selection lines and the hanging handle hit areas. A selection
            // end that is off screen extends the bound to that viewport edge.
            val top = startAnchor?.let { minOf(it.top, endAnchor?.top ?: it.top) } ?: viewport.top
            val bottom = endAnchor?.let { end ->
                maxOf(end.bottom, startAnchor?.bottom ?: end.bottom) - handleTopPx + handleTargetPx
            } ?: viewport.bottom
            val anchorXs = listOfNotNull(startAnchor?.x, endAnchor?.x)
            val anchorX = if (anchorXs.isEmpty()) (viewport.left + viewport.right) / 2f else anchorXs.average().toFloat()
            val selected = remember(canonicalText, selection) {
                canonicalText.substring(selection.startUtf16, selection.endUtf16)
            }
            ReaderSelectionSurfaces(
                definition = definition,
                selected = selected,
                presentationKey = selection,
                viewport = viewport, selectionTop = top, selectionBottom = bottom, anchorX = anchorX, unit = unit,
                onCopy = onCopy, onNarrate = onNarrate, onLookUp = onLookUp, onWikipedia = onWikipedia
            )
        }
    }
}

/** The overlay box clipped to the window's safe drawing area, in overlay pixels. */
private fun safeViewport(size: IntSize, boxInWindow: Offset, insets: SafeInsetsPx, root: IntSize): SelectionViewport {
    val full = SelectionViewport(0f, 0f, size.width.toFloat(), size.height.toFloat())
    if (root.width <= 0 || root.height <= 0) return full
    val clipped = SelectionViewport(
        maxOf(0f, insets.left - boxInWindow.x),
        maxOf(0f, insets.top - boxInWindow.y),
        minOf(size.width.toFloat(), root.width - insets.right - boxInWindow.x),
        minOf(size.height.toFloat(), root.height - insets.bottom - boxInWindow.y)
    )
    return if (clipped.width > 0f && clipped.height > 0f) clipped else full
}

private data class SafeInsetsPx(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Separate definition and action groups, placed by [ReaderSelectionPlacement] and faded in once ready. */
@Composable
private fun ReaderSelectionSurfaces(
    definition: ReaderDefinitionState,
    selected: String,
    presentationKey: ReaderTextSelection,
    viewport: SelectionViewport,
    selectionTop: Float,
    selectionBottom: Float,
    anchorX: Float,
    unit: Float,
    onCopy: () -> Unit,
    onNarrate: () -> Unit,
    onLookUp: () -> Unit,
    onWikipedia: () -> Unit
) {
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
    }
    // A local lookup takes milliseconds; wait briefly so the strip does not jump when the card arrives.
    var waitedForLookup by remember(presentationKey) { mutableStateOf(false) }
    LaunchedEffect(presentationKey) {
        delay(LOOKUP_WAIT_MS)
        waitedForLookup = true
    }
    val pending = definition == ReaderDefinitionState.Pending && !waitedForLookup
    if (pending) return
    val hasCard = ReaderDefinitionRules.showsCard(definition)
    var expanded by remember(selected) { mutableStateOf(false) }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(presentationKey, hasCard) {
        if (reduceMotion) fade.snapTo(1f) else {
            fade.snapTo(0f)
            fade.animateTo(1f, tween(FADE_MS))
        }
    }
    val copyReason = ReaderSelectedTextActions.copyDisabledReason(selected)
    val searchReason = ReaderSelectedTextActions.searchDisabledReason(selected)
    val showWikipedia = ReaderDefinitionRules.showsWikipedia(selected) && searchReason == null
    val orientation = ReaderSelectionPlacement.orientation(viewport.width, unit)

    Layout(
        contents = listOf<@Composable () -> Unit>(
            {
                if (hasCard) Surface(
                    shape = RoundedCornerShape(16.dp),
                    tonalElevation = 6.dp,
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .graphicsLayer { alpha = fade.value }
                        .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                        .semantics {
                            isTraversalGroup = true
                            traversalIndex = 1f
                            paneTitle = "Definition"
                        }
                ) {
                    ReaderDefinitionCard(
                        definition, expanded, onMore = { expanded = true },
                        showWikipedia = showWikipedia, onWikipedia = onWikipedia
                    )
                }
            },
            {
                ReaderSelectionActionStrip(
                    orientation, copyReason, searchReason, onNarrate, onLookUp, onCopy,
                    Modifier.graphicsLayer { alpha = fade.value }
                )
            }
        ),
        modifier = Modifier.fillMaxSize()
    ) { (cardMeasurables, stripMeasurables), constraints ->
        val cardWidth = ReaderSelectionPlacement.cardWidth(viewport.width, unit).roundToInt()
        val card = cardMeasurables.firstOrNull()
        // Expanded cards hold a lazy list, which has no intrinsic height: they take the full cap.
        val natural = when {
            card == null || cardWidth <= 0 -> null
            expanded -> Float.MAX_VALUE
            else -> card.maxIntrinsicHeight(cardWidth).toFloat()
        }
        val placement = ReaderSelectionPlacement.place(viewport, selectionTop, selectionBottom, anchorX, natural, unit)
        val strip = stripMeasurables.firstOrNull()?.measure(
            Constraints.fixed(placement.strip.width.roundToInt(), placement.strip.height.roundToInt())
        )
        val cardPlaceable = placement.card?.let { rect ->
            card?.measure(Constraints.fixed(cardWidth, rect.height.roundToInt().coerceAtLeast(0)))
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placement.card?.let { rect -> cardPlaceable?.place(rect.x.roundToInt(), rect.y.roundToInt()) }
            strip?.place(placement.strip.x.roundToInt(), placement.strip.y.roundToInt())
        }
    }
}

/** Three adjacent 48 dp icon targets in a 152 x 56 dp strip (vertical when the width cannot hold it). */
@Composable
private fun ReaderSelectionActionStrip(
    orientation: SelectionStripOrientation,
    copyDisabledReason: String?,
    searchDisabledReason: String?,
    onPlay: () -> Unit,
    onSearch: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        shadowElevation = 4.dp,
        modifier = modifier
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
            .testTag(ReaderTextSelectionTags.MENU)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 2f
                paneTitle = "Selected text actions"
            }
    ) {
        val buttons: @Composable () -> Unit = {
            SelectionActionButton(
                Icons.Outlined.PlayArrow, "Play the book from here", null, onPlay, ReaderTextSelectionTags.NARRATE
            )
            SelectionActionButton(
                Icons.Outlined.TravelExplore, "Search selected words online", searchDisabledReason, onSearch,
                ReaderTextSelectionTags.LOOK_UP
            )
            SelectionActionButton(
                Icons.Outlined.ContentCopy, "Copy", copyDisabledReason, onCopy, ReaderTextSelectionTags.COPY
            )
        }
        if (orientation == SelectionStripOrientation.Horizontal) {
            Row(Modifier.padding(4.dp)) { buttons() }
        } else {
            Column(Modifier.padding(4.dp)) { buttons() }
        }
    }
}

@Composable
private fun SelectionActionButton(
    icon: ImageVector,
    label: String,
    disabledReason: String?,
    onClick: () -> Unit,
    tag: String
) {
    IconButton(
        onClick = onClick,
        enabled = disabledReason == null,
        modifier = Modifier
            .size(ReaderChromeContract.MIN_TARGET_DP.dp)
            .testTag(tag)
            .semantics {
                contentDescription = label
                if (disabledReason != null) stateDescription = "Unavailable: $disabledReason"
            }
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

private const val LOOKUP_WAIT_MS = 250L
private const val FADE_MS = 120

@Composable
private fun ReaderSelectionHandleControl(
    handle: ReaderSelectionHandle,
    anchor: ReaderSelectionHandleAnchor,
    state: ReaderTextSelectionState,
    onDragMoved: () -> Unit
) {
    val density = LocalDensity.current
    val targetPx = with(density) { ReaderChromeContract.MIN_TARGET_DP.dp.toPx() }
    val stemInsetPx = with(density) { HandleStemInset.toPx() }
    val stemOverlapPx = with(density) { HandleStemOverlap.toPx() }
    val color = MaterialTheme.colorScheme.primary
    val currentAnchor by rememberUpdatedState(anchor)
    val currentOnDragMoved by rememberUpdatedState(onDragMoved)
    val description = if (handle == ReaderSelectionHandle.Start) "Selection start handle" else "Selection end handle"
    val tag = if (handle == ReaderSelectionHandle.Start) {
        ReaderTextSelectionTags.START_HANDLE
    } else ReaderTextSelectionTags.END_HANDLE
    Canvas(
        Modifier
            .offset {
                IntOffset(
                    ReaderTextSelectionMath.safeCoordinate(
                        if (handle == ReaderSelectionHandle.Start) anchor.x - targetPx + stemInsetPx
                        else anchor.x - stemInsetPx
                    ).roundToInt(),
                    ReaderTextSelectionMath.safeCoordinate(anchor.bottom - stemOverlapPx).roundToInt()
                )
            }
            .size(ReaderChromeContract.MIN_TARGET_DP.dp)
            .testTag(tag)
            .semantics {
                contentDescription = description
                traversalIndex = 0f
            }
            // Keyed by handle only: a re-key would cancel the drag each time the handle moves.
            .pointerInput(handle) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val grabbed = currentAnchor
                    state.beginDrag(handle, Offset(grabbed.x, (grabbed.top + grabbed.bottom) / 2f))
                    try {
                        // A visible selection handle already owns the gesture. Do not
                        // discard touch-slop pixels: single-character adjustments need them.
                        drag(down.id) { change ->
                            state.dragBy(change.positionChange())
                            change.consume()
                            currentOnDragMoved()
                        }
                    } finally {
                        state.endDrag()
                    }
                }
            }
    ) {
        // Knobs and target centers sit outward from the range, so even a one-letter
        // selection leaves each visible knob outside the other handle's hit target.
        val stemX = if (handle == ReaderSelectionHandle.Start) size.width - HandleStemInset.toPx()
            else HandleStemInset.toPx()
        val centerX = stemX + if (handle == ReaderSelectionHandle.Start) -HandleKnobOutset.toPx()
            else HandleKnobOutset.toPx()
        val knobCenterY = (HandleStemOverlap + HandleKnobCenterBelowStem).toPx()
        drawLine(color, Offset(stemX, 0f), Offset(centerX, knobCenterY), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(color, HandleKnobRadius.toPx(), Offset(centerX, knobCenterY))
    }
}
