package com.storyglass.narration.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Whole-book linear mapping based on canonical text offsets. */
object ReaderBookScrollbarMath {
    fun canonicalSpan(topOffset: Int?, deepestVisibleOffset: Int?, length: Int): Int {
        if (topOffset == null || deepestVisibleOffset == null || length <= 0) return 0
        return (deepestVisibleOffset - topOffset).coerceIn(0, length)
    }

    fun fraction(offset: Int, length: Int): Float =
        if (length <= 0) 0f else offset.coerceIn(0, length).toFloat() / length

    fun offsetAt(yPx: Float, trackHeightPx: Int, thumbHeightPx: Int, length: Int): Int {
        if (length <= 0 || trackHeightPx <= 0) return 0
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(0)
        val top = (yPx - thumbHeightPx / 2f).coerceIn(0f, travel.toFloat())
        val fraction = if (travel == 0) 0f else top / travel
        return (fraction * length).roundToInt().coerceIn(0, length)
    }

    fun thumbTopPx(offset: Int, length: Int, trackHeightPx: Int, thumbHeightPx: Int): Int {
        val travel = (trackHeightPx - thumbHeightPx).coerceAtLeast(0)
        return (fraction(offset, length) * travel).roundToInt().coerceIn(0, travel)
    }

    fun isTouchOnThumb(yPx: Float, thumbTopPx: Int, thumbHeightPx: Int): Boolean =
        yPx >= thumbTopPx && yPx <= thumbTopPx + thumbHeightPx

    fun offsetForFinger(
        yPx: Float,
        fingerToThumbCenterPx: Float,
        trackHeightPx: Int,
        thumbHeightPx: Int,
        length: Int
    ): Int = offsetAt(yPx - fingerToThumbCenterPx, trackHeightPx, thumbHeightPx, length)
}

internal class ReaderScrollbarVisibilityState(initialScrollPosition: Pair<Int, Int>) {
    private var lastScrollPosition = initialScrollPosition
    private var hideAtUptimeMs = Long.MIN_VALUE

    fun onScrollPositionChanged(position: Pair<Int, Int>, nowUptimeMs: Long, enabled: Boolean): Boolean {
        if (position == lastScrollPosition) return false
        lastScrollPosition = position
        if (!enabled) return false
        hideAtUptimeMs = nowUptimeMs + SCROLLBAR_IDLE_HIDE_DELAY_MS
        return true
    }

    fun restartAfterInteraction(nowUptimeMs: Long) {
        hideAtUptimeMs = nowUptimeMs + SCROLLBAR_IDLE_HIDE_DELAY_MS
    }

    fun isVisible(nowUptimeMs: Long, dragging: Boolean): Boolean =
        dragging || nowUptimeMs < hideAtUptimeMs

    fun millisUntilHidden(nowUptimeMs: Long): Long =
        if (nowUptimeMs >= hideAtUptimeMs) 0L else hideAtUptimeMs - nowUptimeMs
}

/** Compact full-book rail; callers place it inside the reader's safe text area. */
@Composable
fun ReaderBookScrollbar(
    canonicalLength: Int,
    visibleOffset: Int,
    scrollPosition: Pair<Int, Int>,
    enabled: Boolean = true,
    visibleSpan: Int = 0,
    onScrubStart: (Int) -> Unit,
    onScrub: (Int) -> Unit,
    onScrubFinished: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var railHeight by remember(canonicalLength) { mutableIntStateOf(0) }
    var dragging by remember(canonicalLength) { mutableStateOf(false) }
    var dragOffset by remember(canonicalLength) { mutableIntStateOf(visibleOffset) }
    var shownAfterMovement by remember(canonicalLength) { mutableStateOf(false) }
    val visibilityState = remember(canonicalLength) { ReaderScrollbarVisibilityState(scrollPosition) }
    var hideJob by remember(canonicalLength) { mutableStateOf<Job?>(null) }
    val coroutineScope = rememberCoroutineScope()
    fun revealForIdleInterval() {
        visibilityState.restartAfterInteraction(android.os.SystemClock.uptimeMillis())
        shownAfterMovement = true
        hideJob?.cancel()
        hideJob = coroutineScope.launch {
            delay(SCROLLBAR_IDLE_HIDE_DELAY_MS)
            shownAfterMovement = false
        }
    }
    LaunchedEffect(canonicalLength, enabled, scrollPosition) {
        if (!enabled) {
            shownAfterMovement = false
            hideJob?.cancel()
            hideJob = null
        }
        if (visibilityState.onScrollPositionChanged(scrollPosition, android.os.SystemClock.uptimeMillis(), enabled)) {
            shownAfterMovement = true
            hideJob?.cancel()
            hideJob = coroutineScope.launch {
                delay(SCROLLBAR_IDLE_HIDE_DELAY_MS)
                shownAfterMovement = false
            }
        }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val minimumThumbPx = with(density) { 48.dp.roundToPx() }
    val currentVisibleOffset by rememberUpdatedState(visibleOffset)
    val currentVisibleSpan by rememberUpdatedState(visibleSpan)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnScrubFinished by rememberUpdatedState(onScrubFinished)
    val thumbHeight = if (railHeight <= 0) minimumThumbPx else {
        maxOf(minimumThumbPx, railHeight * visibleSpan.coerceAtLeast(0) / canonicalLength.coerceAtLeast(1))
            .coerceAtMost(railHeight)
    }
    val position = if (dragging) dragOffset else visibleOffset
    val dark = isSystemInDarkTheme()
    val ink = MaterialTheme.colorScheme.onSurface
    val track = ink.copy(alpha = if (dark) .24f else .16f)
    val thumb = ink.copy(alpha = if (dragging) .85f else if (dark) .70f else .55f)
    val progress = ReaderBookScrollbarMath.fraction(position, canonicalLength)
    Box(
        modifier = modifier.width(16.dp).fillMaxHeight()
            .onSizeChanged { railHeight = it.height }
            .then(if (enabled && (shownAfterMovement || dragging)) Modifier.semantics {
                contentDescription = "Book position scrollbar"
                progressBarRangeInfo = ProgressBarRangeInfo(progress * 100f, 0f..100f)
                setProgress { percent ->
                    revealForIdleInterval()
                    val target = (percent.coerceIn(0f, 100f) / 100f * canonicalLength).roundToInt()
                    currentOnScrubStart(currentVisibleOffset)
                    currentOnScrub(target)
                    currentOnScrubFinished(target)
                    true
                }
            }.pointerInput(canonicalLength, railHeight, enabled) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (railHeight <= 0 || canonicalLength <= 0) return@awaitEachGesture
                    val startOffset = currentVisibleOffset
                    val gestureThumbHeight = maxOf(
                        minimumThumbPx,
                        railHeight * currentVisibleSpan.coerceAtLeast(0) / canonicalLength.coerceAtLeast(1)
                    ).coerceAtMost(railHeight)
                    val thumbTop = ReaderBookScrollbarMath.thumbTopPx(
                        startOffset, canonicalLength, railHeight, gestureThumbHeight
                    )
                    val grabWidth = with(density) { 16.dp.toPx() }
                    if (down.position.x < size.width - grabWidth ||
                        !ReaderBookScrollbarMath.isTouchOnThumb(down.position.y, thumbTop, gestureThumbHeight)) {
                        return@awaitEachGesture
                    }

                    val fingerToThumbCenter = down.position.y - (thumbTop + gestureThumbHeight / 2f)
                    val slopCrossing = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                        change.consume()
                    } ?: return@awaitEachGesture

                    var current = startOffset
                    dragging = true
                    dragOffset = startOffset
                    currentOnScrubStart(startOffset)
                    try {
                        current = ReaderBookScrollbarMath.offsetForFinger(
                            slopCrossing.position.y,
                            fingerToThumbCenter,
                            railHeight,
                            gestureThumbHeight,
                            canonicalLength
                        )
                        dragOffset = current
                        if (current != startOffset) currentOnScrub(current)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.pressed) {
                                current = ReaderBookScrollbarMath.offsetForFinger(
                                    change.position.y,
                                    fingerToThumbCenter,
                                    railHeight,
                                    gestureThumbHeight,
                                    canonicalLength
                                )
                                dragOffset = current
                                currentOnScrub(current)
                                change.consume()
                            } else break
                        }
                    } finally {
                        dragging = false
                        if (currentEnabled) revealForIdleInterval()
                        currentOnScrubFinished(current)
                    }
                }
            } else Modifier)
            .testTag("reader-book-scrollbar")
    ) {
        Canvas(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(16.dp)
                .graphicsLayer { alpha = if (enabled && (shownAfterMovement || dragging)) 1f else 0f }
        ) {
            val trackWidth = 4.dp.toPx()
            val thumbWidth = if (dragging) 8.dp.toPx() else trackWidth
            val left = size.width - thumbWidth
            val top = ReaderBookScrollbarMath.thumbTopPx(position, canonicalLength, size.height.roundToInt(), thumbHeight)
            drawRoundRect(track, Offset(size.width - trackWidth, 0f), Size(trackWidth, size.height), trackWidth / 2f)
            drawRoundRect(thumb, Offset(left, top.toFloat()), Size(thumbWidth, thumbHeight.toFloat()), thumbWidth / 2f)
        }
    }
}

private fun DrawScope.drawRoundRect(color: Color, topLeft: Offset, size: Size, radius: Float) =
    drawRoundRect(color, topLeft, size, androidx.compose.ui.geometry.CornerRadius(radius, radius))

private const val SCROLLBAR_IDLE_HIDE_DELAY_MS = 2_500L
