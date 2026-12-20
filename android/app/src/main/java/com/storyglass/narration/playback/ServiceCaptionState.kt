package com.storyglass.narration.playback

import com.storyglass.narration.core.OffsetMapper
import com.storyglass.narration.core.Segment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ServiceCaptionSnapshot(
    val bookId: String,
    val bookTitle: String,
    /** Display text ending at [currentWordEnd]; it may include a bounded timing estimate. */
    val displayText: String,
    val currentWordStart: Int,
    val currentWordEnd: Int,
    val playing: Boolean,
    val askPhase: PocketAskPhase,
    val revision: Long,
    /** False when audio is in an accepted-timing gap, so no stale word is emphasized. */
    val hasCurrentWord: Boolean = true
) {
    init {
        require(bookId.isNotBlank() && bookTitle.isNotBlank())
        require(currentWordStart in 0..displayText.length)
        require(currentWordEnd in currentWordStart..displayText.length)
    }
}

/** Same-process, read-only state for explicitly opened caption surfaces. */
object ServiceCaptionState {
    private val mutable = MutableStateFlow<ServiceCaptionSnapshot?>(null)
    @Volatile private var refresh: (() -> Unit)? = null
    val snapshots: StateFlow<ServiceCaptionSnapshot?> = mutable.asStateFlow()

    fun hasSubscribers(): Boolean = mutable.subscriptionCount.value > 0

    /** Caption surfaces call this after subscribing or returning to the foreground. */
    fun requestRefresh() {
        refresh?.invoke()
    }

    internal fun bindRefresh(callback: (() -> Unit)?) {
        refresh = callback
    }

    @Synchronized fun publish(snapshot: ServiceCaptionSnapshot) {
        mutable.value = snapshot
    }

    @Synchronized fun clear() {
        mutable.value = null
    }
}

object ServiceCaptionSnapshotBuilder {
    const val MAX_DISPLAY_UTF16 = 4_000

    fun build(
        bookId: String,
        bookTitle: String,
        canonicalText: String,
        displayWordStart: Int,
        displayWordEnd: Int,
        playing: Boolean,
        askPhase: PocketAskPhase,
        revision: Long,
        hasCurrentWord: Boolean = true
    ): ServiceCaptionSnapshot {
        val end = displayWordEnd.coerceIn(0, canonicalText.length)
        val wordStart = displayWordStart.coerceIn(0, end)
        var start = (end - MAX_DISPLAY_UTF16).coerceAtLeast(0)
        if (start > 0 && start < canonicalText.length && Character.isLowSurrogate(canonicalText[start])) start++
        val display = canonicalText.substring(start, end)
        val displayedWord = if (hasCurrentWord && wordStart == end) {
            OffsetMapper.words(Segment(display, 0)).lastOrNull()
        } else {
            null
        }
        return ServiceCaptionSnapshot(
            bookId = bookId,
            bookTitle = bookTitle,
            displayText = display,
            currentWordStart = displayedWord?.start
                ?: (wordStart - start).coerceIn(0, display.length),
            currentWordEnd = displayedWord?.endExclusive ?: display.length,
            hasCurrentWord = hasCurrentWord,
            playing = playing,
            askPhase = askPhase,
            revision = revision
        )
    }
}
