package com.storyglass.narration.persistence

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * The library needs the edition's durable add time when a book has never been
 * read. Keep that timestamp as a projection so it does not get written into
 * any reading or session column.
 */
data class LibraryBookRow(
    @Embedded val book: BookEntity,
    val importedAtEpochMs: Long?,
    // Presentation only. Ask and export still authenticate the bytes on use.
    val linkedBibleEditionId: String? = null
) {
    /** Latest real library event; importing is not a reading event. */
    val recencyAtEpochMs: Long
        get() = maxOf(book.lastReadAtEpochMs ?: 0L, importedAtEpochMs ?: 0L, book.updatedAtEpochMs)
}

@Dao
interface StoryGlassDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBook(book: BookEntity): Long

    @Update
    suspend fun updateBook(book: BookEntity)

    @Query("SELECT * FROM books ORDER BY title, bookId")
    fun observeBooks(): Flow<List<BookEntity>>

    @Query("""
        SELECT books.*, imported_editions.importedAtEpochMs AS importedAtEpochMs,
               provenance.editionId AS linkedBibleEditionId
        FROM books
        LEFT JOIN imported_editions ON imported_editions.bookId = books.bookId
        LEFT JOIN authenticated_bundles AS bundle ON bundle.editionId = imported_editions.editionId
        LEFT JOIN bundle_provenance AS provenance
          ON provenance.bundleId = bundle.bundleId AND provenance.editionId = bundle.editionId
    """)
    fun observeLibraryBooks(): Flow<List<LibraryBookRow>>

    @Query("SELECT * FROM books WHERE bookId = :bookId")
    suspend fun book(bookId: String): BookEntity?

    /** Explicit import recency without inventing a read session or modifying progress. */
    @Query("UPDATE books SET updatedAtEpochMs = MAX(updatedAtEpochMs, :now) WHERE bookId = :bookId")
    suspend fun markImportedBookRecent(bookId: String, now: Long): Int

    @Query("SELECT * FROM books WHERE bookId = :bookId")
    fun observeBook(bookId: String): Flow<BookEntity?>

    @Query("DELETE FROM books WHERE bookId = :bookId")
    suspend fun deleteExactBook(bookId: String): Int

    @Transaction
    suspend fun retireSyntheticFixture(bookId: String, now: Long): Boolean {
        if (bookId != "synthetic-observatory-v1" || book(bookId) == null) return false
        if (readerState()?.activeBookId == bookId) {
            putReaderState(ReaderStateEntity(
                route = ReaderStateEntity.LIBRARY,
                activeBookId = null,
                activeSessionId = null,
                updatedAtEpochMs = now
            ))
        }
        return deleteExactBook(bookId) == 1
    }

    @Insert
    suspend fun insertSession(session: ReadingSessionEntity): Long

    @Query("SELECT * FROM session_starts WHERE sessionId = :sessionId")
    suspend fun session(sessionId: String): ReadingSessionEntity?

    @Query("SELECT * FROM session_starts WHERE bookId = :bookId ORDER BY startedAtEpochMs DESC, sessionRowId DESC")
    fun observeSessions(bookId: String): Flow<List<ReadingSessionEntity>>

    @Query("SELECT * FROM session_starts WHERE bookId = :bookId ORDER BY startedAtEpochMs DESC, sessionRowId DESC")
    suspend fun sessions(bookId: String): List<ReadingSessionEntity>

    @Query("UPDATE session_starts SET lastCanonicalOffset = :offset, lastCheckpointAtEpochMs = :checkpointAtEpochMs WHERE sessionId = :sessionId AND endedAtEpochMs IS NULL AND :checkpointAtEpochMs >= lastCheckpointAtEpochMs")
    suspend fun updateOpenSessionCheckpoint(sessionId: String, offset: Int, checkpointAtEpochMs: Long): Int

    @Query("UPDATE session_starts SET furthestExploredCanonicalOffset = MAX(COALESCE(furthestExploredCanonicalOffset, startCanonicalOffset), :offset) WHERE sessionId = :sessionId AND endedAtEpochMs IS NULL")
    suspend fun raiseOpenSessionFurthest(sessionId: String, offset: Int): Int

    @Query("UPDATE session_starts SET furthestExploredCanonicalOffset = MAX(COALESCE(furthestExploredCanonicalOffset, startCanonicalOffset), :offset) WHERE sessionId = :sessionId AND bookId = :bookId")
    suspend fun raiseRetainedSessionFurthest(bookId: String, sessionId: String, offset: Int): Int

    @Query("UPDATE session_starts SET narrationCanonicalOffset = :offset, lastCheckpointAtEpochMs = :checkpointAtEpochMs WHERE sessionId = :sessionId AND endedAtEpochMs IS NULL AND :checkpointAtEpochMs >= lastCheckpointAtEpochMs")
    suspend fun updateOpenSessionNarration(sessionId: String, offset: Int, checkpointAtEpochMs: Long): Int

    @Query("UPDATE session_starts SET lastCanonicalOffset = :offset, furthestExploredCanonicalOffset = MAX(COALESCE(furthestExploredCanonicalOffset, startCanonicalOffset), :offset), lastCheckpointAtEpochMs = :endedAtEpochMs, endedAtEpochMs = :endedAtEpochMs WHERE sessionId = :sessionId AND endedAtEpochMs IS NULL")
    suspend fun finishOpenSession(sessionId: String, offset: Int, endedAtEpochMs: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId AND canonicalOffset = :offset LIMIT 1")
    suspend fun bookmarkAt(bookId: String, offset: Int): BookmarkEntity?

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAtEpochMs DESC, bookmarkRowId DESC")
    fun observeBookmarks(bookId: String): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAtEpochMs DESC, bookmarkRowId DESC")
    suspend fun bookmarks(bookId: String): List<BookmarkEntity>

    @Query("DELETE FROM bookmarks WHERE bookmarkRowId = :rowId")
    suspend fun deleteBookmark(rowId: Long)

    @Query("DELETE FROM bookmarks WHERE bookId = :bookId AND canonicalOffset = :offset")
    suspend fun deleteBookmarkAt(bookId: String, offset: Int): Int

    @Transaction
    suspend fun setBookmarkAt(bookId: String, offset: Int, desired: Boolean, now: Long): Boolean {
        val book = book(bookId) ?: return false
        val exact = offset.coerceIn(0, book.canonicalLength)
        val existing = bookmarkAt(bookId, exact)
        if (desired && existing == null) insertBookmark(
            BookmarkEntity(bookId = bookId, canonicalOffset = exact, createdAtEpochMs = now)
        )
        if (!desired && existing != null) deleteBookmarkAt(bookId, exact)
        return desired
    }

    @Transaction
    suspend fun toggleBookmarkAt(bookId: String, offset: Int, now: Long): Boolean {
        val book = book(bookId) ?: return false
        val exact = offset.coerceIn(0, book.canonicalLength)
        val desired = bookmarkAt(bookId, exact) == null
        return setBookmarkAt(bookId, exact, desired, now)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putReaderState(state: ReaderStateEntity)

    @Query("SELECT * FROM reader_state WHERE singletonId = 1")
    fun observeReaderState(): Flow<ReaderStateEntity?>

    @Query("SELECT * FROM reader_state WHERE singletonId = 1")
    suspend fun readerState(): ReaderStateEntity?

    @Query("UPDATE books SET currentCanonicalOffset = :offset, updatedAtEpochMs = :updatedAt, lastReadAtEpochMs = :updatedAt WHERE bookId = :bookId AND currentCanonicalOffset != :offset")
    suspend fun updateProgressDistinct(bookId: String, offset: Int, updatedAt: Long): Int

    @Query("UPDATE books SET narrationCanonicalOffset = :offset WHERE bookId = :bookId AND (narrationCanonicalOffset IS NULL OR narrationCanonicalOffset != :offset)")
    suspend fun updateNarrationProgressDistinct(bookId: String, offset: Int): Int

    @Transaction
    /** Every explicit library open begins a new session at the book's saved visual position. */
    suspend fun openBookTransaction(
        bookId: String,
        now: Long,
        idleTimeoutEpochMs: Long,
        sessionId: String,
        firstOpenOffset: Int? = null
    ): BookEntity? {
        val targetBook = book(bookId) ?: return null
        val state = readerState()
        val active = state?.activeSessionId?.let { session(it) }
        val validActive = active?.takeIf {
            it.bookId == state?.activeBookId && it.endedAtEpochMs == null && !it.legacyEndUnknown
        }
        val neverRead = targetBook.currentCanonicalOffset == 0 && targetBook.narrationCanonicalOffset == null &&
            !targetBook.manualReadingPosition && targetBook.lastReadAtEpochMs == null &&
            targetBook.readAheadReturnOffset == null && state?.activeBookId != bookId &&
            importedEditionForBook(bookId)?.importedAtEpochMs == targetBook.updatedAtEpochMs &&
            sessions(bookId).isEmpty() && bookmarks(bookId).isEmpty()
        val start = (firstOpenOffset?.takeIf { neverRead && it in 0 until targetBook.canonicalLength }
            ?: targetBook.currentCanonicalOffset).coerceIn(0, targetBook.canonicalLength)
        updateBook(targetBook.copy(currentCanonicalOffset = start, updatedAtEpochMs = now, lastReadAtEpochMs = now))
        if (validActive != null) {
            val endAt = now.coerceAtLeast(validActive.lastCheckpointAtEpochMs)
            book(validActive.bookId)?.let { activeBook ->
                val offset = activeBook.currentCanonicalOffset.coerceIn(0, activeBook.canonicalLength)
                finishOpenSession(validActive.sessionId,
                    if (validActive.bookId == bookId) offset else validActive.lastCanonicalOffset,
                    endAt)
            }
        }
        if (start != targetBook.currentCanonicalOffset) updateProgressDistinct(bookId, start, now)
        val record = ReadingSessionEntity(
            sessionId = sessionId,
            bookId = bookId,
            startCanonicalOffset = start,
            startedAtEpochMs = now,
            lastCanonicalOffset = start,
            lastCheckpointAtEpochMs = now,
            narrationCanonicalOffset = targetBook.narrationCanonicalOffset
        )
        insertSession(record)
        putReaderState(ReaderStateEntity(
            route = ReaderStateEntity.READER,
            activeBookId = bookId,
            activeSessionId = sessionId,
            updatedAtEpochMs = now
        ))
        return targetBook.copy(currentCanonicalOffset = start, updatedAtEpochMs = now, lastReadAtEpochMs = now)
    }

    /** Playback continues the current session; only explicit opens and history jumps create sessions. */
    @Transaction
    suspend fun ensurePlaybackSessionTransaction(
        bookId: String,
        offset: Int,
        now: Long,
        idleTimeoutEpochMs: Long,
        sessionId: String,
        readingPosition: Boolean = false,
        confirmedNarrationOffset: Int? = null
    ): ReadingSessionEntity? {
        val state = readerState() ?: return null
        if (state.activeBookId != bookId) return null
        val book = book(bookId) ?: return null
        val exact = (if (book.manualReadingPosition && !readingPosition) book.currentCanonicalOffset else offset)
            .coerceIn(0, book.canonicalLength)
        val active = state.activeSessionId?.let { session(it) }
        if (active?.bookId == bookId && active.endedAtEpochMs == null && !active.legacyEndUnknown) {
            if (now < active.lastCheckpointAtEpochMs) return null
            updateOpenSessionCheckpoint(active.sessionId, exact, now)
            if (!readingPosition) {
                val narrationOffset = (confirmedNarrationOffset ?: offset).coerceIn(0, book.canonicalLength)
                updateOpenSessionNarration(active.sessionId, narrationOffset, now)
                updateNarrationProgressDistinct(bookId, narrationOffset)
            }
            raiseOpenSessionFurthest(active.sessionId, exact)
            updateProgressDistinct(bookId, exact, now)
            return session(active.sessionId)
        }
        // Only an explicit library open or history jump starts a new session.
        val start = book.currentCanonicalOffset.coerceIn(0, book.canonicalLength)
        val record = ReadingSessionEntity(
            sessionId = sessionId,
            bookId = bookId,
            startCanonicalOffset = start,
            startedAtEpochMs = now,
            lastCanonicalOffset = exact,
            lastCheckpointAtEpochMs = now,
            narrationCanonicalOffset = confirmedNarrationOffset?.coerceIn(0, book.canonicalLength) ?: book.narrationCanonicalOffset
        )
        val rowId = insertSession(record)
        putReaderState(state.copy(activeSessionId = sessionId, updatedAtEpochMs = now))
        if (!readingPosition && confirmedNarrationOffset != null) {
            updateNarrationProgressDistinct(bookId, confirmedNarrationOffset.coerceIn(0, book.canonicalLength))
        }
        updateProgressDistinct(bookId, exact, now)
        return record.copy(sessionRowId = rowId)
    }

    /** Updates only the reader state's active, unended session. */
    @Transaction
    suspend fun checkpointActiveSessionTransaction(bookId: String, offset: Int, now: Long): Boolean {
        val state = readerState()
        if (state?.activeBookId != bookId) return false
        val sessionId = state.activeSessionId ?: return false
        val session = session(sessionId) ?: return false
        val book = book(bookId) ?: return false
        if (session.bookId != bookId || session.endedAtEpochMs != null || session.legacyEndUnknown) return false
        val clamped = offset.coerceIn(0, book.canonicalLength)
        if (book.manualReadingPosition) {
            if (updateOpenSessionNarration(sessionId, clamped, now) == 0) return false
            updateNarrationProgressDistinct(bookId, clamped)
            return true
        }
        if (updateOpenSessionCheckpoint(sessionId, clamped, now) == 0) return false
        if (updateOpenSessionNarration(sessionId, clamped, now) == 0) return false
        updateNarrationProgressDistinct(bookId, clamped)
        raiseOpenSessionFurthest(sessionId, clamped)
        updateProgressDistinct(bookId, clamped, now)
        return true
    }

    /** Records visual exploration without moving the saved position or narration cursor. */
    @Transaction
    suspend fun recordExploredPositionTransaction(bookId: String, offset: Int, expectedSessionId: String? = null): Boolean {
        val book = book(bookId) ?: return false
        val clamped = offset.coerceIn(0, book.canonicalLength)
        if (expectedSessionId != null) {
            val expected = session(expectedSessionId) ?: return false
            if (expected.bookId != bookId) return false
            // A delayed viewport flush may arrive after a newer session was opened.
            // Its explicit session id scopes this max-only update to the old row.
            return raiseRetainedSessionFurthest(bookId, expectedSessionId, clamped) == 1
        }
        val state = readerState()
        if (state?.activeBookId != bookId) return false
        val sessionId = state.activeSessionId ?: return false
        val active = session(sessionId) ?: return false
        if (active.bookId != bookId || active.endedAtEpochMs != null || active.legacyEndUnknown) return false
        return raiseOpenSessionFurthest(sessionId, clamped) == 1
    }

    /** Stores a confirmed narration cursor separately from visual reading. */
    @Transaction
    suspend fun checkpointNarrationPositionTransaction(bookId: String, offset: Int, now: Long): Boolean {
        val state = readerState()
        if (state?.activeBookId != bookId) return false
        val sessionId = state.activeSessionId ?: return false
        val active = session(sessionId) ?: return false
        val book = book(bookId) ?: return false
        if (active.bookId != bookId || active.endedAtEpochMs != null || active.legacyEndUnknown || now < active.lastCheckpointAtEpochMs) return false
        val clamped = offset.coerceIn(0, book.canonicalLength)
        if (updateOpenSessionNarration(sessionId, clamped, now) == 0) return false
        updateNarrationProgressDistinct(bookId, clamped)
        if (!book.manualReadingPosition) {
            updateOpenSessionCheckpoint(sessionId, clamped, now)
            raiseOpenSessionFurthest(sessionId, clamped)
            updateProgressDistinct(bookId, clamped, now)
        }
        return true
    }

    /** Only advancing playback owns the reading page; explicit seeks use navigation transactions. */
    @Transaction
    suspend fun checkpointPlaybackPositionTransaction(
        bookId: String, readingOffset: Int, confirmedOffset: Int,
        narrationAdvancing: Boolean, observedAt: Long
    ): Boolean {
        val state = readerState() ?: return false
        if (state.activeBookId != bookId) return false
        val active = state.activeSessionId?.let { session(it) } ?: return false
        val book = book(bookId) ?: return false
        if (active.bookId != bookId || active.endedAtEpochMs != null || active.legacyEndUnknown ||
            observedAt < maxOf(active.lastCheckpointAtEpochMs, book.updatedAtEpochMs)) return false
        // Equal-millisecond manual gestures win over an earlier queued audio event.
        if (book.manualReadingPosition && narrationAdvancing && observedAt == book.updatedAtEpochMs) return false
        val reading = readingOffset.coerceIn(0, book.canonicalLength)
        val confirmed = confirmedOffset.coerceIn(0, book.canonicalLength)
        if (updateOpenSessionNarration(active.sessionId, confirmed, observedAt) == 0) return false
        updateNarrationProgressDistinct(bookId, confirmed)
        if (narrationAdvancing) {
            if (narrationAdvancing && book.manualReadingPosition) {
                updateBook(requireNotNull(book(bookId)).copy(manualReadingPosition = false))
            }
            updateOpenSessionCheckpoint(active.sessionId, reading, observedAt)
            raiseOpenSessionFurthest(active.sessionId, reading)
            updateProgressDistinct(bookId, reading, observedAt)
        }
        return true
    }

    /** Every changed reading position belongs to a session, even while paused. */
    @Transaction
    suspend fun checkpointReaderPositionTransaction(
        bookId: String, offset: Int, now: Long,
        idleTimeoutEpochMs: Long = LibraryRepository.SESSION_IDLE_TIMEOUT_MS,
        sessionId: String = java.util.UUID.randomUUID().toString()
    ): Boolean {
        val state = readerState() ?: return false
        if (state.activeBookId != bookId) return false
        if (state.activeSessionId?.let { session(it) }?.lastCheckpointAtEpochMs?.let { now < it } == true) return false
        val book = book(bookId) ?: return false
        val clamped = offset.coerceIn(0, book.canonicalLength)
        if (book.manualReadingPosition) {
            val sessionId = state.activeSessionId ?: return false
            if (updateOpenSessionNarration(sessionId, clamped, now) == 0) return false
            updateNarrationProgressDistinct(bookId, clamped)
            return true
        }
        updateNarrationProgressDistinct(bookId, clamped)
        return recordReadingPositionTransaction(bookId, clamped, now, idleTimeoutEpochMs, sessionId)
    }

    @Transaction
    suspend fun checkpointManualReadingPositionTransaction(
        bookId: String, offset: Int, now: Long, sessionId: String
    ): Boolean {
        if (readerState()?.activeBookId != bookId) return false
        val book = book(bookId) ?: return false
        val recorded = recordReadingPositionTransaction(
            bookId, offset, now, LibraryRepository.SESSION_IDLE_TIMEOUT_MS, sessionId
        )
        if (recorded) book(bookId)?.let { updated ->
            updateBook(updated.copy(
                manualReadingPosition = true,
                narrationCanonicalOffset = updated.narrationCanonicalOffset ?: book.currentCanonicalOffset
            ))
        }
        return recorded
    }

    /** Visual takeover changes the reader position while retaining the saved audio position. */
    @Transaction
    suspend fun checkpointVisualTakeoverTransaction(
        bookId: String, offset: Int, narrationOffset: Int, now: Long, sessionId: String
    ): Boolean {
        if (readerState()?.activeBookId != bookId) return false
        val book = book(bookId) ?: return false
        val preservedNarration = narrationOffset.coerceIn(0, book.canonicalLength)
        val recorded = recordReadingPositionTransaction(
            bookId, offset, now, LibraryRepository.SESSION_IDLE_TIMEOUT_MS, sessionId
        )
        if (!recorded) return false
        val updated = book(bookId) ?: return false
        updateBook(updated.copy(manualReadingPosition = true, narrationCanonicalOffset = preservedNarration))
        val activeSessionId = readerState()?.activeSessionId ?: return false
        val activeSession = session(activeSessionId) ?: return false
        if (activeSession.endedAtEpochMs != null || activeSession.legacyEndUnknown) return false
        return updateOpenSessionNarration(activeSessionId, preservedNarration, now) == 1
    }

    @Transaction
    suspend fun recordReadingPositionTransaction(
        bookId: String, offset: Int, now: Long, idleTimeoutEpochMs: Long, sessionId: String
    ): Boolean {
        val state = readerState()
        if (state?.activeBookId != bookId) return false
        val book = book(bookId) ?: return false
        val clamped = offset.coerceIn(0, book.canonicalLength)
        val active = state.activeSessionId?.let { session(it) }?.takeIf {
            it.bookId == bookId && it.endedAtEpochMs == null && !it.legacyEndUnknown
        }
        // An unchanged pause/restore checkpoint must not create a phantom session.
        if (clamped == book.currentCanonicalOffset &&
            (active == null || now - active.lastCheckpointAtEpochMs >= idleTimeoutEpochMs)) return true
        if (active != null && now < active.lastCheckpointAtEpochMs) return false
        return ensurePlaybackSessionTransaction(bookId, clamped, now, idleTimeoutEpochMs, sessionId, readingPosition = true) != null
    }

    /** Preserve the pre-jump endpoint before recording an explicit navigation. */
    @Transaction
    suspend fun navigateReaderPositionTransaction(
        bookId: String, offset: Int, now: Long, sessionId: String, confirmedOffset: Int = offset
    ): Boolean {
        val state = readerState() ?: return false
        if (state.activeBookId != bookId) return false
        val book = book(bookId) ?: return false
        val target = offset.coerceIn(0, book.canonicalLength)
        val active = state.activeSessionId?.let { session(it) }?.takeIf {
            it.bookId == bookId && it.endedAtEpochMs == null && !it.legacyEndUnknown
        }
        if (active != null && now < active.lastCheckpointAtEpochMs) return false
        // A sparse recording can locate the page more precisely than its last measured word.
        val confirmed = confirmedOffset.coerceIn(0, book.canonicalLength)
        updateBook(book.copy(manualReadingPosition = false, narrationCanonicalOffset = confirmed, readAheadReturnOffset = null))
        if (active != null) {
            if (updateOpenSessionCheckpoint(active.sessionId, target, now) == 0) return false
            raiseOpenSessionFurthest(active.sessionId, target)
            updateOpenSessionNarration(active.sessionId, confirmed, now)
        }
        updateProgressDistinct(bookId, target, now)
        return true
    }

    /** A history selection always starts a fresh session and leaves the selected record untouched. */
    @Transaction
    suspend fun jumpToHistoricalPositionTransaction(
        bookId: String, offset: Int, now: Long, sessionId: String
    ): Boolean {
        val state = readerState() ?: return false
        if (state.activeBookId != bookId) return false
        val book = book(bookId) ?: return false
        val target = offset.coerceIn(0, book.canonicalLength)
        val active = state.activeSessionId?.let { session(it) }?.takeIf {
            it.bookId == bookId && it.endedAtEpochMs == null && !it.legacyEndUnknown
        }
        if (active != null && now < active.lastCheckpointAtEpochMs) return false
        if (active != null) finishOpenSession(active.sessionId, book.currentCanonicalOffset, now)
        val preservedNarration = (book.narrationCanonicalOffset ?: book.currentCanonicalOffset)
            .coerceIn(0, book.canonicalLength)
        updateBook(book.copy(manualReadingPosition = true, narrationCanonicalOffset = preservedNarration, readAheadReturnOffset = null))
        if (target != book.currentCanonicalOffset) updateProgressDistinct(bookId, target, now)
        val row = ReadingSessionEntity(
            sessionId = sessionId,
            bookId = bookId,
            startCanonicalOffset = target,
            startedAtEpochMs = now,
            lastCanonicalOffset = target,
            lastCheckpointAtEpochMs = now,
            narrationCanonicalOffset = preservedNarration
        )
        val rowId = insertSession(row)
        putReaderState(state.copy(activeSessionId = sessionId, updatedAtEpochMs = now))
        return rowId > 0
    }

    @Query("SELECT MAX(furthestExploredCanonicalOffset) FROM session_starts WHERE bookId = :bookId")
    suspend fun lifetimeFurthestExplored(bookId: String): Int?

    /** Finalizes only the reader state's active, unended session. Safe to repeat. */
    @Transaction
    suspend fun prepareReadAheadResumeTransaction(
        bookId: String, priorAudioOffset: Int, now: Long, sessionId: String
    ): Int? {
        val book = book(bookId) ?: return null
        if (!book.manualReadingPosition) return null
        val target = book.currentCanonicalOffset.coerceIn(0, book.canonicalLength)
        if (!navigateReaderPositionTransaction(bookId, target, now, sessionId)) return null
        val prior = priorAudioOffset.coerceIn(0, book.canonicalLength)
        book(bookId)?.let { updateBook(it.copy(readAheadReturnOffset = prior.takeIf { it != target })) }
        return target
    }

    @Transaction
    suspend fun consumeReadAheadReturnTransaction(bookId: String, now: Long, sessionId: String): Int? {
        val target = book(bookId)?.readAheadReturnOffset ?: return null
        return target.takeIf { navigateReaderPositionTransaction(bookId, target, now, sessionId) }
    }

    @Transaction
    suspend fun endActiveSessionTransaction(bookId: String, offset: Int, now: Long): Boolean {
        val state = readerState()
        if (state?.activeBookId != bookId) return false
        val sessionId = state.activeSessionId ?: return false
        val session = session(sessionId) ?: return false
        if (session.bookId != bookId || session.legacyEndUnknown) return false
        if (session.endedAtEpochMs != null) return true
        if (now < session.lastCheckpointAtEpochMs) return false
        val book = book(bookId) ?: return false
        val clamped = (if (book.manualReadingPosition) book.currentCanonicalOffset else offset).coerceIn(0, book.canonicalLength)
        if (finishOpenSession(sessionId, clamped, now) == 0) return false
        updateProgressDistinct(bookId, clamped, now)
        return true
    }

    @Transaction
    suspend fun restoreTransaction(now: Long, idleTimeoutEpochMs: Long): RestoredReader {
        val state = readerState() ?: ReaderStateEntity(route = ReaderStateEntity.LIBRARY, activeBookId = null, activeSessionId = null, updatedAtEpochMs = now).also { putReaderState(it) }
        if (state.route != ReaderStateEntity.READER && state.route != ReaderStateEntity.LIBRARY) {
            val repaired = ReaderStateEntity(route = ReaderStateEntity.LIBRARY, activeBookId = null, activeSessionId = null, updatedAtEpochMs = now)
            putReaderState(repaired)
            return RestoredReader(repaired, null)
        }
        val book = state.activeBookId?.let { book(it) }
        if (book == null && state.activeBookId != null) {
            val repaired = ReaderStateEntity(route = ReaderStateEntity.LIBRARY, activeBookId = null, activeSessionId = null, updatedAtEpochMs = now)
            putReaderState(repaired)
            return RestoredReader(repaired, null)
        }
        if (book == null) return RestoredReader(state, null)
        val session = state.activeSessionId?.let { session(it) }
        val validSession = session?.takeIf {
            it.bookId == book.bookId && it.endedAtEpochMs == null && !it.legacyEndUnknown
        }
        val restoredState = when {
            state.activeSessionId != null && validSession == null ->
                state.copy(activeSessionId = null, updatedAtEpochMs = now).also { putReaderState(it) }
            else -> state
        }
        val clamped = book.currentCanonicalOffset.coerceIn(0, book.canonicalLength)
        val restoredBook = if (clamped == book.currentCanonicalOffset) book else book.copy(currentCanonicalOffset = clamped, updatedAtEpochMs = now).also { updateBook(it) }
        return RestoredReader(restoredState, restoredBook)
    }

    @Transaction
    suspend fun readerBackTransaction(bookId: String, offset: Int, now: Long, confirmedOffset: Int? = null) {
        if (confirmedOffset == null) checkpointReaderPositionTransaction(bookId, offset, now)
        else checkpointPlaybackPositionTransaction(bookId, offset, confirmedOffset, false, now)
        readerState()?.takeIf { it.activeBookId == bookId }?.let { state ->
            putReaderState(state.copy(route = ReaderStateEntity.LIBRARY, updatedAtEpochMs = now))
        }
    }

    @Query("SELECT * FROM chat_conversations WHERE bookId = :bookId AND modelStableId = :modelStableId AND spoilerMode = :spoilerMode LIMIT 1")
    suspend fun chatConversation(bookId: String, modelStableId: String, spoilerMode: String): ChatConversationEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertChatConversation(conversation: ChatConversationEntity): Long

    @Update
    suspend fun updateChatConversation(conversation: ChatConversationEntity)

    @Insert
    suspend fun insertChatTurn(turn: ChatTurnEntity): Long

    @Insert
    suspend fun insertChatUsage(usage: ChatUsageEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLockScreenAskReceipt(receipt: LockScreenAskReceiptEntity): Long

    @Query("SELECT * FROM lock_screen_ask_receipts WHERE jobId = :jobId")
    suspend fun lockScreenAskReceipt(jobId: String): LockScreenAskReceiptEntity?

    @Query("SELECT * FROM chat_usage WHERE assistantTurnRowId = :assistantTurnRowId")
    suspend fun chatUsage(assistantTurnRowId: Long): ChatUsageEntity?

    @Query("SELECT * FROM chat_turns WHERE conversationId = :conversationId ORDER BY turnRowId")
    fun observeChatTurns(conversationId: String): Flow<List<ChatTurnEntity>>

    @Query("SELECT * FROM chat_turns WHERE conversationId = :conversationId ORDER BY turnRowId")
    suspend fun chatTurns(conversationId: String): List<ChatTurnEntity>

    @Query("SELECT * FROM chat_turns WHERE conversationId = :conversationId ORDER BY turnRowId DESC LIMIT :limit")
    suspend fun recentChatTurns(conversationId: String, limit: Int): List<ChatTurnEntity>

    @Query("DELETE FROM chat_turns WHERE conversationId = :conversationId")
    suspend fun deleteChatTurns(conversationId: String)

    @Query("SELECT * FROM chat_conversations WHERE bookId = :bookId AND spoilerMode = 'OFF' AND lastBoundarySeq > :boundarySeq")
    suspend fun unsafeSpoilerOffConversations(bookId: String, boundarySeq: Int): List<ChatConversationEntity>

    @Query("SELECT * FROM chat_conversations WHERE bookId = :bookId AND spoilerMode IN ('OFF:BOOK_PREFIX', 'ON:BOOK_PREFIX') AND lastBoundarySeq IS NOT NULL AND lastBoundarySeq > :boundarySeq")
    suspend fun unsafeBookPrefixConversations(bookId: String, boundarySeq: Int): List<ChatConversationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putChatPreference(preference: ChatPreferenceEntity)

    @Query("SELECT * FROM chat_preferences WHERE singletonId = 1")
    fun observeChatPreference(): Flow<ChatPreferenceEntity?>

    @Query("SELECT * FROM chat_preferences WHERE singletonId = 1")
    suspend fun chatPreference(): ChatPreferenceEntity?

    @Transaction
    suspend fun prepareChatConversation(
        conversation: ChatConversationEntity,
        currentBoundarySeq: Int,
        resetAllModesOnBackward: Boolean = false
    ): ChatConversationEntity {
        val unsafe = if (resetAllModesOnBackward) {
            unsafeBookPrefixConversations(conversation.bookId, currentBoundarySeq)
        } else {
            unsafeSpoilerOffConversations(conversation.bookId, currentBoundarySeq)
        }
        unsafe.forEach {
            deleteChatTurns(it.conversationId)
            updateChatConversation(it.copy(lastBoundarySeq = currentBoundarySeq, updatedAtEpochMs = conversation.updatedAtEpochMs))
        }
        val existing = chatConversation(conversation.bookId, conversation.modelStableId, conversation.spoilerMode)
        if (existing != null) {
            val updated = if (existing.spoilerMode == "OFF" || resetAllModesOnBackward) existing.copy(
                lastBoundarySeq = currentBoundarySeq,
                updatedAtEpochMs = conversation.updatedAtEpochMs
            ) else existing.copy(updatedAtEpochMs = conversation.updatedAtEpochMs)
            updateChatConversation(updated)
            return updated
        }
        insertChatConversation(conversation)
        return chatConversation(conversation.bookId, conversation.modelStableId, conversation.spoilerMode)
            ?: error("Conversation insert failed")
    }

    @Transaction
    suspend fun appendCompleteExchange(user: ChatTurnEntity, assistant: ChatTurnEntity, usage: ChatUsageEntity) {
        require(user.role == "USER" && assistant.role == "ASSISTANT")
        require(user.conversationId == assistant.conversationId)
        insertChatTurn(user)
        val assistantTurnRowId = insertChatTurn(assistant)
        require(usage.assistantTurnRowId == 0L && usage.conversationId == assistant.conversationId)
        insertChatUsage(usage.copy(assistantTurnRowId = assistantTurnRowId))
    }

    @Transaction
    suspend fun appendCompleteExchangeWithReceipt(
        user: ChatTurnEntity, assistant: ChatTurnEntity, usage: ChatUsageEntity, jobId: String
    ): LockScreenAskReceiptEntity {
        lockScreenAskReceipt(jobId)?.let { return it }
        require(user.role == "USER" && assistant.role == "ASSISTANT" && user.conversationId == assistant.conversationId)
        insertChatTurn(user)
        val assistantId = insertChatTurn(assistant)
        insertChatUsage(usage.copy(assistantTurnRowId = assistantId))
        val receipt = LockScreenAskReceiptEntity(jobId, assistant.conversationId, assistantId, usage.createdAtEpochMs)
        require(insertLockScreenAskReceipt(receipt) != -1L)
        return receipt
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertImportedEdition(edition: ImportedEditionEntity): Long

    @Query("SELECT * FROM imported_editions WHERE bookId = :bookId LIMIT 1")
    suspend fun importedEditionForBook(bookId: String): ImportedEditionEntity?

    @Query("SELECT * FROM imported_editions WHERE editionId = :editionId LIMIT 1")
    suspend fun importedEdition(editionId: String): ImportedEditionEntity?

    @Query("SELECT editionId FROM imported_editions")
    suspend fun importedEditionIds(): List<String>

    /** Fills one missing author by exact imported-edition identity and changes no reading state. */
    @Transaction
    suspend fun backfillImportedAuthorIfBlank(editionId: String, author: String): Boolean {
        val normalized = author.trim().replace(Regex("\\s+"), " ")
        require(normalized.isNotEmpty() && normalized.length <= 200 && normalized.none(Char::isISOControl)) {
            "Invalid author"
        }
        val edition = importedEdition(editionId) ?: return false
        val current = book(edition.bookId) ?: return false
        if (!current.author.isNullOrBlank()) return false
        updateBook(current.copy(author = normalized))
        return true
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAuthenticatedBundle(bundle: AuthenticatedBundleEntity)

    @Query("SELECT * FROM authenticated_bundles WHERE editionId = :editionId LIMIT 1")
    suspend fun authenticatedBundle(editionId: String): AuthenticatedBundleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBundleProvenance(provenance: BundleProvenanceEntity)

    @Query("SELECT * FROM bundle_provenance WHERE bundleId = :bundleId LIMIT 1")
    suspend fun bundleProvenance(bundleId: String): BundleProvenanceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAudiobookAttachment(attachment: AudiobookAttachmentEntity)

    @Query("SELECT * FROM audiobook_attachments WHERE editionId = :editionId LIMIT 1")
    suspend fun audiobookAttachmentForEdition(editionId: String): AudiobookAttachmentEntity?

    @Query("""SELECT a.manifestSha256 FROM imported_editions e
        JOIN audiobook_attachments a ON a.editionId = e.editionId WHERE e.bookId = :bookId""")
    suspend fun audiobookManifestForBook(bookId: String): String?

    @Query("SELECT storageRootPath FROM audiobook_attachments")
    suspend fun audiobookStorageRoots(): List<String>

    @Query("DELETE FROM audiobook_attachments WHERE editionId = :editionId")
    suspend fun deleteAudiobookAttachmentForEdition(editionId: String): Int

    @Transaction
    suspend fun activateAudiobookAttachment(attachment: AudiobookAttachmentEntity) {
        require(importedEdition(attachment.editionId) != null)
        putAudiobookAttachment(attachment)
    }

    @Transaction
    suspend fun activateAuthenticatedBundle(bundle: AuthenticatedBundleEntity, provenance: BundleProvenanceEntity) {
        require(bundle.bundleId == provenance.bundleId && bundle.editionId == provenance.editionId)
        putAuthenticatedBundle(bundle)
        putBundleProvenance(provenance)
    }

    @Transaction
    suspend fun publishImportedEdition(book: BookEntity, edition: ImportedEditionEntity) {
        val current = importedEdition(edition.editionId)
        if (current != null) {
            require(current == edition.copy(importedAtEpochMs = current.importedAtEpochMs)) { "Edition identity collision" }
            // Re-imports may discover metadata that was absent on the original
            // import. Fill only blank fields; preserve reading state, timestamp,
            // and all published file paths.
            book(current.bookId)?.let { existingBook ->
                val title = existingBook.title.takeIf(String::isNotBlank) ?: book.title
                val author = existingBook.author?.takeIf(String::isNotBlank) ?: book.author
                if (title != existingBook.title || author != existingBook.author) {
                    updateBook(existingBook.copy(title = title, author = author))
                }
            }
            return
        }
        require(insertBook(book) != -1L) { "Book identity collision" }
        require(insertImportedEdition(edition) != -1L) { "Edition publication failed" }
    }

    @Transaction
    suspend fun publishImportedEditionWithBundle(
        book: BookEntity,
        edition: ImportedEditionEntity,
        bundle: AuthenticatedBundleEntity,
        provenance: BundleProvenanceEntity
    ) {
        publishImportedEdition(book, edition)
        require(bundle.editionId == edition.editionId && provenance.editionId == edition.editionId)
        activateAuthenticatedBundle(bundle, provenance)
    }

    /** Activates all supplied .cb components together; omitted components never delete existing attachments. */
    @Transaction
    suspend fun publishCompleteBook(
        book: BookEntity,
        edition: ImportedEditionEntity,
        bundle: AuthenticatedBundleEntity?,
        provenance: BundleProvenanceEntity?,
        audiobook: AudiobookAttachmentEntity?
    ) {
        require((bundle == null) == (provenance == null))
        require(audiobook == null || audiobook.editionId == edition.editionId)
        if (bundle != null && provenance != null) publishImportedEditionWithBundle(book, edition, bundle, provenance)
        else publishImportedEdition(book, edition)
        if (audiobook != null) activateAudiobookAttachment(audiobook)
    }

    /** Replaces one exact imported edition after its successor and Story Bundle are ready. */
    @Transaction
    suspend fun replaceImportedBook(oldBookId: String, newBookId: String, now: Long): Boolean {
        if (oldBookId == newBookId) return false
        val oldBook = book(oldBookId) ?: return false
        val newBook = book(newBookId) ?: return false
        val newEdition = importedEditionForBook(newBookId) ?: return false
        if (authenticatedBundle(newEdition.editionId) == null || oldBook.title != newBook.title) return false
        val oldBookmarks = bookmarks(oldBookId)
        val oldSessions = sessions(oldBookId)
        val state = readerState()
        if (state?.activeBookId == oldBookId) {
            putReaderState(ReaderStateEntity(
                route = ReaderStateEntity.LIBRARY,
                activeBookId = null,
                activeSessionId = null,
                updatedAtEpochMs = now
            ))
        }
        require(deleteExactBook(oldBookId) == 1)
        fun scaled(offset: Int): Int = if (oldBook.canonicalLength <= 0) 0 else
            (offset.toLong() * newBook.canonicalLength / oldBook.canonicalLength)
                .toInt().coerceIn(0, newBook.canonicalLength)
        updateBook(newBook.copy(
            currentCanonicalOffset = scaled(oldBook.currentCanonicalOffset),
            manualReadingPosition = oldBook.manualReadingPosition,
            narrationCanonicalOffset = oldBook.narrationCanonicalOffset?.let(::scaled),
            lastReadAtEpochMs = oldBook.lastReadAtEpochMs,
            readAheadReturnOffset = oldBook.readAheadReturnOffset?.let(::scaled),
            updatedAtEpochMs = maxOf(now, oldBook.updatedAtEpochMs)
        ))
        oldBookmarks.forEach { bookmark ->
            insertBookmark(bookmark.copy(
                bookmarkRowId = 0,
                bookId = newBookId,
                canonicalOffset = scaled(bookmark.canonicalOffset)
            ))
        }
        oldSessions.forEach { session ->
            insertSession(session.copy(
                sessionRowId = 0,
                bookId = newBookId,
                startCanonicalOffset = scaled(session.startCanonicalOffset),
                lastCanonicalOffset = scaled(session.lastCanonicalOffset),
                furthestExploredCanonicalOffset = session.furthestExploredCanonicalOffset?.let(::scaled),
                narrationCanonicalOffset = session.narrationCanonicalOffset?.let(::scaled)
            ))
        }
        return true
    }
}
