package com.storyglass.narration.reader

import java.text.DateFormat
import java.util.Date

data class ReaderSessionHistory(
    val stableId: String,
    val startCanonicalOffset: Int,
    val startedAtEpochMs: Long,
    val lastCanonicalOffset: Int = startCanonicalOffset,
    val lastCheckpointAtEpochMs: Long = startedAtEpochMs,
    val endedAtEpochMs: Long? = null,
    val active: Boolean = false,
    val legacyEndUnknown: Boolean = false,
    val furthestExploredCanonicalOffset: Int? = null,
    val narrationCanonicalOffset: Int? = null
)

data class ReaderSessionHistoryRow(
    val stableId: String,
    val headline: String,
    val startedAt: String,
    val checkpointAt: String,
    val status: String,
    val startCanonicalOffset: Int,
    /** The recorded end. Null means that the end is unknown. */
    val endCanonicalOffset: Int?,
    val startPercentage: Int,
    val endPercentage: Int?,
    val endAvailable: Boolean,
    /** Kept for callers compiled against the earlier history-row shape. */
    val checkpointCanonicalOffset: Int,
    val checkpointLabel: String,
    val semantics: String,
    val furthestExploredCanonicalOffset: Int? = null,
    val narrationCanonicalOffset: Int? = null
)

data class ReaderBookmarkHistory(
    val stableId: String,
    val canonicalOffset: Int,
    val createdAtEpochMs: Long
)

data class ReaderHistoryRow(
    val stableId: String,
    val canonicalOffset: Int,
    val headline: String,
    val timestamp: String,
    val semantics: String
)

object ReaderHistoryPresentation {
    fun sessionRows(
        sessions: List<ReaderSessionHistory>,
        formatTimestamp: (Long) -> String = ReaderHistoryTimestamp::format,
        canonicalLength: Int = 0
    ): List<ReaderSessionHistoryRow> = sessions.mapIndexed { index, session ->
        // DAO history is newest first. The ordinal is chronological: oldest is 1.
        val ordinal = sessions.size - index
        val started = formatTimestamp(session.startedAtEpochMs)
        val checkpointAt = formatTimestamp(session.endedAtEpochMs ?: session.lastCheckpointAtEpochMs)
        val recent = if (index == 0) ", most recent" else ""
        // Legacy rows predate durable endpoint recording. A later session's
        // start is not evidence of the earlier session's end because old
        // releases allowed unrecorded jumps between sessions.
        val endOffset = if (session.legacyEndUnknown) null else session.lastCanonicalOffset
        val startOffset = session.startCanonicalOffset
        val startPercent = ReaderProgressPresentation.percent(startOffset, canonicalLength)
        val endPercent = endOffset?.let { ReaderProgressPresentation.percent(it, canonicalLength) }
        val checkpointLabel = "End"
        val status = when {
            session.active -> "Active; latest saved ${formatTimestamp(session.lastCheckpointAtEpochMs)}"
            session.endedAtEpochMs != null -> "Ended $checkpointAt"
            session.legacyEndUnknown -> "Legacy session; end unknown"
            else -> "Last saved $checkpointAt"
        }
        ReaderSessionHistoryRow(
            stableId = session.stableId,
            headline = "Session $ordinal",
            startedAt = started,
            checkpointAt = checkpointAt,
            status = status,
            startCanonicalOffset = startOffset,
            endCanonicalOffset = endOffset,
            startPercentage = startPercent,
            endPercentage = endPercent,
            endAvailable = endOffset != null,
            // The old field had no nullable endpoint. Keep it usable for old
            // callers while all session UI uses endCanonicalOffset/endAvailable.
            checkpointCanonicalOffset = endOffset ?: startOffset,
            checkpointLabel = checkpointLabel,
            semantics = "Session $ordinal of ${sessions.size}$recent, started $started at ${startPercent}%; $status; " +
                if (endPercent != null) "ended at ${endPercent}%" else "end position unknown",
            furthestExploredCanonicalOffset = session.furthestExploredCanonicalOffset,
            narrationCanonicalOffset = session.narrationCanonicalOffset
        )
    }

    fun bookmarkRows(
        bookmarks: List<ReaderBookmarkHistory>,
        formatTimestamp: (Long) -> String = ReaderHistoryTimestamp::format
    ): List<ReaderHistoryRow> = bookmarks.mapIndexed { index, bookmark ->
        val ordinal = index + 1
        val timestamp = formatTimestamp(bookmark.createdAtEpochMs)
        ReaderHistoryRow(
            bookmark.stableId,
            bookmark.canonicalOffset,
            "Bookmark $ordinal",
            timestamp,
            "Bookmark $ordinal of ${bookmarks.size}, $timestamp, Position ${bookmark.canonicalOffset}"
        )
    }
}

object ReaderHistoryTimestamp {
    fun format(epochMs: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))
}

object ReaderHistoryNavigation {
    fun activate(canonicalOffset: Int, seek: (Int) -> Unit, dismiss: () -> Unit) {
        seek(canonicalOffset)
        dismiss()
    }
}
