package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderHistoryTest {
    private val timestamp: (Long) -> String = { "TIME-$it" }

    @Test fun completeOrderedSessionsAndBookmarksProduceStableRowsWithoutCaps() {
        val sessions = (10 downTo 1).map { ReaderSessionHistory("session-$it", it * 10, it.toLong()) }
        val sessionRows = ReaderHistoryPresentation.sessionRows(sessions, timestamp, canonicalLength = 100)
        assertEquals(10, sessionRows.size)
        assertEquals((10 downTo 1).map { "session-$it" }, sessionRows.map { it.stableId })
        assertEquals(100, sessionRows.first().startCanonicalOffset)
        assertEquals(10, sessionRows.last().startCanonicalOffset)
        assertEquals(10, sessionRows.first().headline.removePrefix("Session ").toInt())
        assertEquals(1, sessionRows.last().headline.removePrefix("Session ").toInt())
        assertEquals(100, sessionRows.first().startPercentage)
        assertEquals(10, sessionRows.last().startPercentage)
        assertTrue(sessionRows.first().semantics.contains("most recent"))

        val bookmarks = (20 downTo 1).map { ReaderBookmarkHistory("bookmark-$it", it, it.toLong()) }
        val bookmarkRows = ReaderHistoryPresentation.bookmarkRows(bookmarks, timestamp)
        assertEquals(20, bookmarkRows.size)
        assertEquals("bookmark-20", bookmarkRows.first().stableId)
        assertEquals("bookmark-1", bookmarkRows.last().stableId)
    }

    @Test fun sessionRowsShowRecordedEndpointsAndKeepLegacyBoundaryUnknown() {
        val rows = ReaderHistoryPresentation.sessionRows(listOf(
            ReaderSessionHistory("ended", 12, 100, 48, 200, endedAtEpochMs = 250,
                furthestExploredCanonicalOffset = 72, narrationCanonicalOffset = 44),
            ReaderSessionHistory("legacy", 7, 50, legacyEndUnknown = true)
        ), timestamp, canonicalLength = 100)

        assertEquals(12, rows[0].startCanonicalOffset)
        assertEquals(12, rows[0].startPercentage)
        assertEquals(48, rows[0].checkpointCanonicalOffset)
        assertEquals(48, rows[0].endCanonicalOffset)
        assertEquals(48, rows[0].endPercentage)
        assertEquals("End", rows[0].checkpointLabel)
        assertEquals(72, rows[0].furthestExploredCanonicalOffset)
        assertEquals(44, rows[0].narrationCanonicalOffset)
        assertTrue(rows[0].status.startsWith("Ended"))
        assertEquals(null, rows[1].endCanonicalOffset)
        assertEquals(null, rows[1].endPercentage)
        assertEquals(false, rows[1].endAvailable)
        assertTrue(rows[1].status.contains("unknown"))
    }

    @Test fun unknownLegacyEndRemainsVisibleButUnavailableWithoutNextSession() {
        val row = ReaderHistoryPresentation.sessionRows(listOf(
            ReaderSessionHistory("legacy", 7, 50, legacyEndUnknown = true)
        ), timestamp, canonicalLength = 100).single()

        assertEquals(null, row.endCanonicalOffset)
        assertEquals(null, row.endPercentage)
        assertEquals(false, row.endAvailable)
        assertEquals("End", row.checkpointLabel)
        assertTrue(row.status.contains("unknown"))
    }

    @Test fun equalEndpointsStillExposeBothButtonsAndPercentages() {
        val row = ReaderHistoryPresentation.sessionRows(listOf(
            ReaderSessionHistory("equal", 73, 100, 73, 120, endedAtEpochMs = 130)
        ), timestamp, canonicalLength = 100).single()

        assertEquals(73, row.startCanonicalOffset)
        assertEquals(73, row.endCanonicalOffset)
        assertEquals(73, row.startPercentage)
        assertEquals(73, row.endPercentage)
        assertTrue(row.endAvailable)
    }

    @Test fun adjacentSessionEndpointsRemainTheSameReadingBoundary() {
        val rows = ReaderHistoryPresentation.sessionRows(listOf(
            // DAO order: newest first; chronological ordinals are 3, 2, 1.
            ReaderSessionHistory("three", 80, 300, 100, 320, endedAtEpochMs = 330),
            ReaderSessionHistory("two", 50, 200, 80, 220, endedAtEpochMs = 230),
            ReaderSessionHistory("one", 10, 100, 50, 120, endedAtEpochMs = 130)
        ), timestamp, canonicalLength = 100)

        assertEquals(3, rows[0].headline.removePrefix("Session ").toInt())
        assertEquals(2, rows[1].headline.removePrefix("Session ").toInt())
        assertEquals(1, rows[2].headline.removePrefix("Session ").toInt())
        assertEquals(rows[1].startCanonicalOffset, rows[2].endCanonicalOffset)
        assertEquals(rows[0].startCanonicalOffset, rows[1].endCanonicalOffset)
    }

    @Test fun percentageUsesLongArithmeticForLargeCanonicalText() {
        val length = 21_474_836
        val row = ReaderHistoryPresentation.sessionRows(listOf(
            ReaderSessionHistory("large", 10_737_418, 100, 21_474_835, 120, endedAtEpochMs = 130)
        ), timestamp, canonicalLength = length).single()

        assertEquals(50, row.startPercentage)
        assertEquals(99, row.endPercentage)
    }

    @Test fun activationSeeksExactOffsetBeforeDismissAndTouchesNoOtherState() {
        val events = mutableListOf<String>()
        ReaderHistoryNavigation.activate(73, { events += "seek:$it" }, { events += "dismiss" })
        assertEquals(listOf("seek:73", "dismiss"), events)
    }

    @Test fun emptyAndTimestampContractsRemainDeterministic() {
        assertTrue(ReaderHistoryPresentation.sessionRows(emptyList(), timestamp).isEmpty())
        assertTrue(ReaderHistoryPresentation.bookmarkRows(emptyList(), timestamp).isEmpty())
    }
}
