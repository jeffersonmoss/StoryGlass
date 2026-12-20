package com.storyglass.narration.persistence

import com.storyglass.narration.core.SyntheticFixture
import java.util.UUID
import kotlinx.coroutines.flow.Flow

class LibraryRepository(
    private val dao: StoryGlassDao,
    private val now: () -> Long = System::currentTimeMillis,
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
    private val readingStart: (ImportedEditionEntity) -> Int? = { null }
) {
    companion object { const val SESSION_IDLE_TIMEOUT_MS = 30 * 60 * 1000L }
    fun books(): Flow<List<BookEntity>> = dao.observeBooks()

    /** Library projection with persisted import time kept separate from reading state. */
    fun libraryBooks(): Flow<List<LibraryBookRow>> = dao.observeLibraryBooks()
    fun readerState(): Flow<ReaderStateEntity?> = dao.observeReaderState()
    fun book(bookId: String): Flow<BookEntity?> = dao.observeBook(bookId)
    fun bookmarks(bookId: String): Flow<List<BookmarkEntity>> = dao.observeBookmarks(bookId)
    fun sessions(bookId: String): Flow<List<ReadingSessionEntity>> = dao.observeSessions(bookId)

    suspend fun seedSyntheticFixture() {
        val fixture = BookEntity(
            bookId = SyntheticFixture.BOOK_ID,
            title = SyntheticFixture.TITLE,
            canonicalLength = SyntheticFixture.text.length,
            currentCanonicalOffset = 0,
            updatedAtEpochMs = now(),
            fixtureVersion = SyntheticFixture.VERSION
        )
        val existing = dao.book(SyntheticFixture.BOOK_ID)
        if (existing == null) dao.insertBook(fixture)
        else if (existing.fixtureVersion != fixture.fixtureVersion || existing.canonicalLength != fixture.canonicalLength) {
            dao.updateBook(existing.copy(
                title = fixture.title,
                canonicalLength = fixture.canonicalLength,
                currentCanonicalOffset = existing.currentCanonicalOffset.coerceIn(0, fixture.canonicalLength),
                updatedAtEpochMs = now(),
                fixtureVersion = fixture.fixtureVersion
            ))
        }
    }

    /** Runtime retirement is exact; tests may still seed the fixture explicitly. */
    suspend fun retireSyntheticFixture(): Boolean =
        dao.retireSyntheticFixture(SyntheticFixture.BOOK_ID, now())

    suspend fun restore(): RestoredReader = dao.restoreTransaction(now(), SESSION_IDLE_TIMEOUT_MS)

    suspend fun currentState(): ReaderStateEntity? = dao.readerState()

    suspend fun currentBook(bookId: String): BookEntity? = dao.book(bookId)

    suspend fun importedEdition(bookId: String): ImportedEditionEntity? = dao.importedEditionForBook(bookId)

    suspend fun audiobookManifestForBook(bookId: String): String? = dao.audiobookManifestForBook(bookId)

    suspend fun openBookFromLibrary(bookId: String): BookEntity? =
        dao.openBookTransaction(bookId, now(), SESSION_IDLE_TIMEOUT_MS, newSessionId(),
            dao.importedEditionForBook(bookId)?.let(readingStart))

    suspend fun checkpoint(bookId: String, offset: Int): Boolean {
        val book = dao.book(bookId) ?: return false
        val exact = offset.coerceIn(0, book.canonicalLength)
        if (exact == book.currentCanonicalOffset) return false
        if (dao.readerState()?.activeBookId != bookId) openBookFromLibrary(bookId) ?: return false
        return checkpointReaderPosition(bookId, exact)
    }

    /**
     * Lightweight playback hook: call at the existing checkpoint cadence, not
     * for word/highlight updates. It resolves the durable active session inside
     * the same transaction that advances the book position.
     */
    suspend fun checkpointActiveSession(bookId: String, offset: Int): Boolean =
        dao.checkpointActiveSessionTransaction(bookId, offset, now())

    /** Raises only a session's visual maximum; an expected id can flush a delayed peak after it closes. */
    suspend fun checkpointExploredPosition(bookId: String, offset: Int, expectedSessionId: String? = null): Boolean =
        dao.recordExploredPositionTransaction(bookId, offset, expectedSessionId)

    /** Persists a confirmed narration cursor in its own per-session field. */
    suspend fun checkpointNarrationPosition(bookId: String, offset: Int): Boolean =
        dao.checkpointNarrationPositionTransaction(bookId, offset, now())

    /** Reading follows the audio estimate; spoiler/resume boundaries remain confirmed. */
    suspend fun checkpointPlaybackPosition(
        bookId: String, readingOffset: Int, confirmedOffset: Int,
        narrationAdvancing: Boolean, observedAtEpochMs: Long
    ): Boolean = dao.checkpointPlaybackPositionTransaction(
        bookId, readingOffset, confirmedOffset, narrationAdvancing, observedAtEpochMs
    )

    /** Persists a confirmed position and records a session for every position change. */
    suspend fun checkpointReaderPosition(bookId: String, offset: Int): Boolean =
        dao.checkpointReaderPositionTransaction(bookId, offset, now(), SESSION_IDLE_TIMEOUT_MS, newSessionId())

    suspend fun navigateReaderPosition(bookId: String, offset: Int, confirmedOffset: Int = offset): Boolean =
        dao.navigateReaderPositionTransaction(bookId, offset, now(), newSessionId(), confirmedOffset)

    suspend fun checkpointManualReadingPosition(bookId: String, offset: Int): Boolean =
        dao.checkpointManualReadingPositionTransaction(bookId, offset, now(), newSessionId())

    /** Visual takeover advances visual reading while preserving both narration cursors. */
    suspend fun takeVisualReadingPosition(bookId: String, offset: Int, narrationOffset: Int): Boolean =
        dao.checkpointVisualTakeoverTransaction(bookId, offset, narrationOffset, now(), newSessionId())

    suspend fun prepareReadAheadResume(bookId: String, priorAudioOffset: Int): Int? =
        dao.prepareReadAheadResumeTransaction(bookId, priorAudioOffset, now(), newSessionId())

    suspend fun consumeReadAheadReturn(bookId: String): Int? =
        dao.consumeReadAheadReturnTransaction(bookId, now(), newSessionId())

    /** Playback resumes or continues the current record. */
    suspend fun ensurePlaybackSession(bookId: String, offset: Int, confirmedOffset: Int? = null): ReadingSessionEntity? =
        dao.ensurePlaybackSessionTransaction(bookId, offset, now(), SESSION_IDLE_TIMEOUT_MS, newSessionId(),
            confirmedNarrationOffset = confirmedOffset)

    /** Call only for a true stop or completion. */
    suspend fun endActiveSession(bookId: String, offset: Int): Boolean =
        dao.endActiveSessionTransaction(bookId, offset, now())

    suspend fun readerBack(bookId: String, offset: Int, confirmedOffset: Int? = null) =
        dao.readerBackTransaction(bookId, offset, now(), confirmedOffset)

    suspend fun addBookmark(bookId: String, offset: Int): BookmarkEntity? {
        val book = dao.book(bookId) ?: return null
        val clamped = offset.coerceIn(0, book.canonicalLength)
        dao.bookmarkAt(bookId, clamped)?.let { return it }
        val created = now()
        val rowId = dao.insertBookmark(BookmarkEntity(bookId = bookId, canonicalOffset = clamped, createdAtEpochMs = created))
        return if (rowId >= 0) BookmarkEntity(rowId, bookId, clamped, created) else dao.bookmarkAt(bookId, clamped)
    }

    suspend fun deleteBookmark(rowId: Long) = dao.deleteBookmark(rowId)

    suspend fun toggleBookmark(bookId: String, confirmedOffset: Int): BookmarkToggleResult {
        val book = dao.book(bookId) ?: return BookmarkToggleResult(bookId, confirmedOffset, false)
        val exact = confirmedOffset.coerceIn(0, book.canonicalLength)
        return BookmarkToggleResult(bookId, exact, dao.toggleBookmarkAt(bookId, exact, now()))
    }

    suspend fun restoreBookmark(toggle: BookmarkToggleResult) {
        dao.setBookmarkAt(toggle.bookId, toggle.canonicalOffset, !toggle.bookmarked, now())
    }

    suspend fun jump(bookId: String, offset: Int): Int? {
        val book = dao.book(bookId) ?: return null
        val clamped = offset.coerceIn(0, book.canonicalLength)
        if (dao.readerState()?.activeBookId != bookId) openBookFromLibrary(bookId) ?: return null
        return clamped.takeIf { navigateReaderPosition(bookId, clamped) }
    }

    /** History navigation always creates a new active record; the selected past record is immutable. */
    suspend fun navigateSessionHistory(bookId: String, offset: Int): Boolean =
        dao.jumpToHistoricalPositionTransaction(bookId, offset, now(), newSessionId())

    suspend fun lifetimeFurthestExplored(bookId: String): Int? =
        dao.lifetimeFurthestExplored(bookId)
}

data class BookmarkToggleResult(
    val bookId: String,
    val canonicalOffset: Int,
    val bookmarked: Boolean
)
