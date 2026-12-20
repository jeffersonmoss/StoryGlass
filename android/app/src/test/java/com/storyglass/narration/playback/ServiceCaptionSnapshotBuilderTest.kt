package com.storyglass.narration.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceCaptionSnapshotBuilderTest {
    @Test fun snapshotEndsAtDisplayedWordAndMapsItsRelativeRange() {
        val text = "Earlier words. Current future spoiler"
        val currentStart = text.indexOf("Current")
        val currentEnd = currentStart + "Current".length
        val snapshot = ServiceCaptionSnapshotBuilder.build(
            "book", "Title", text, currentStart, currentEnd, true, PocketAskPhase.IDLE, 1
        )
        assertEquals("Current", snapshot.displayText.substring(snapshot.currentWordStart, snapshot.currentWordEnd))
        assertTrue(snapshot.displayText.endsWith("Current"))
        assertFalse(snapshot.displayText.contains("future"))
    }

    @Test fun longPrefixIsBoundedWithoutSplittingASurrogatePair() {
        val text = "a".repeat(ServiceCaptionSnapshotBuilder.MAX_DISPLAY_UTF16) + "😀word future"
        val end = text.indexOf(" future")
        val wordStart = text.indexOf("word")
        val snapshot = ServiceCaptionSnapshotBuilder.build(
            "book", "Title", text, wordStart, end, false, PocketAskPhase.LISTENING, 2
        )
        assertTrue(snapshot.displayText.length <= ServiceCaptionSnapshotBuilder.MAX_DISPLAY_UTF16)
        assertFalse(snapshot.displayText.firstOrNull()?.let(Character::isLowSurrogate) == true)
        assertEquals("word", snapshot.displayText.substring(snapshot.currentWordStart, snapshot.currentWordEnd))
    }

    @Test fun pausedV2GapDisplaysLastConfirmedWordWithoutReadingFutureText() {
        val text = "Before last. Future spoiler"
        val confirmedEnd = text.indexOf('.')
        val snapshot = ServiceCaptionSnapshotBuilder.build(
            "book", "Title", text, confirmedEnd, confirmedEnd,
            false, PocketAskPhase.IDLE, 3
        )

        assertEquals("last", snapshot.displayText.substring(
            snapshot.currentWordStart, snapshot.currentWordEnd
        ))
        assertEquals("Before last", snapshot.displayText)
        assertFalse(snapshot.displayText.contains("Future"))
    }

    @Test fun timingGapShowsConfirmedContextWithoutAStaleCurrentWord() {
        val text = "Before last. Missing Future spoiler"
        val confirmedEnd = text.indexOf('.')
        val snapshot = ServiceCaptionSnapshotBuilder.build(
            "book", "Title", text, confirmedEnd, confirmedEnd,
            true, PocketAskPhase.IDLE, 4, hasCurrentWord = false
        )

        assertFalse(snapshot.hasCurrentWord)
        assertEquals(snapshot.displayText.length, snapshot.currentWordStart)
        assertEquals(snapshot.displayText.length, snapshot.currentWordEnd)
        assertEquals("Before last", snapshot.displayText)
    }
}
