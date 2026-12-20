package com.storyglass.narration.persistence

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.core.SyntheticFixture
import com.storyglass.narration.library.LibraryBook
import com.storyglass.narration.library.LibraryShelf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryRepositoryTest {
    private lateinit var database: StoryGlassDatabase
    private lateinit var dao: StoryGlassDao
    private var time = 100L
    private var session = 0

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            StoryGlassDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = database.storyGlassDao()
    }

    @After fun tearDown() = database.close()

    private fun repository() = LibraryRepository(dao, now = { time++ }, newSessionId = { "session-${++session}" })

    private suspend fun assertSessionChain(
        bookId: String,
        expectedStarts: List<Int>,
        expectedEnds: List<Int>
    ) {
        val chain = dao.sessions(bookId).sortedBy { it.sessionRowId }
        assertEquals(expectedStarts, chain.map { it.startCanonicalOffset })
        assertEquals(expectedEnds, chain.map { it.lastCanonicalOffset })
        assertEquals(
            chain.dropLast(1).map { it.lastCanonicalOffset },
            chain.drop(1).map { it.startCanonicalOffset }
        )
    }

    @Test fun runtimeRetirementDeletesOnlyExactSyntheticFixtureAndReturnsToLibrary() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        val real = BookEntity("imported:${"a".repeat(64)}", "Real", 10, 3, 7, "production-content-addressed-v1")
        dao.insertBook(real)
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)

        assertTrue(repository.retireSyntheticFixture())
        assertNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(real, dao.book(real.bookId))
        assertEquals(ReaderStateEntity.LIBRARY, dao.readerState()?.route)
        assertNull(dao.readerState()?.activeBookId)
        assertFalse(repository.retireSyntheticFixture())
    }

    @Test fun freshRestoreIsLibraryAndManualOpenStartsOneSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        val fresh = repository.restore()
        assertEquals(ReaderStateEntity.LIBRARY, fresh.state.route)
        assertTrue(dao.sessions(SyntheticFixture.BOOK_ID).isEmpty())

        val opened = requireNotNull(repository.openBookFromLibrary(SyntheticFixture.BOOK_ID))
        assertEquals(0, opened.currentCanonicalOffset)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))

        repository.restore()
        repository.checkpoint(SyntheticFixture.BOOK_ID, 40)
        repository.jump(SyntheticFixture.BOOK_ID, 20)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertEquals(
            dao.sessions(SyntheticFixture.BOOK_ID).maxBy { it.sessionRowId }.sessionId,
            dao.readerState()?.activeSessionId
        )
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(20))
    }

    @Test fun `v1 fixture migrates in place preserving offset session and bookmark children`() = runBlocking {
        val repository = repository()
        dao.insertBook(BookEntity(SyntheticFixture.BOOK_ID, SyntheticFixture.TITLE,
            SyntheticFixture.originalPrefix.length, 40, 1, "1"))
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val session = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 40))
        val bookmark = requireNotNull(repository.addBookmark(SyntheticFixture.BOOK_ID, 33))
        repository.seedSyntheticFixture()
        val migrated = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(SyntheticFixture.VERSION, migrated.fixtureVersion)
        assertEquals(SyntheticFixture.text.length, migrated.canonicalLength)
        assertEquals(40, migrated.currentCanonicalOffset)
        assertEquals(session.sessionId, dao.sessions(SyntheticFixture.BOOK_ID).single().sessionId)
        assertEquals(bookmark.canonicalOffset, dao.bookmarks(SyntheticFixture.BOOK_ID).single().canonicalOffset)
    }

    @Test fun readerBackCheckpointsActiveSessionAndExplicitReopenStartsFreshAtSavedOffset() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0)
        repository.readerBack(SyntheticFixture.BOOK_ID, 75)
        assertEquals(ReaderStateEntity.LIBRARY, dao.readerState()?.route)
        assertEquals(SyntheticFixture.BOOK_ID, dao.readerState()?.activeBookId)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertEquals(75, dao.sessions(SyntheticFixture.BOOK_ID).single().lastCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(75))

        val reopened = requireNotNull(repository.openBookFromLibrary(SyntheticFixture.BOOK_ID))
        assertEquals(75, reopened.currentCanonicalOffset)
        assertEquals(2, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0, 75), listOf(75, 75))
    }

    @Test fun libraryNavigationKeepsSessionForBackgroundCheckpointProcessRestoreAndShortResume() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val opened = requireNotNull(dao.readerState()?.activeSessionId)
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 44)
        repository.readerBack(SyntheticFixture.BOOK_ID, 44)
        assertEquals(ReaderStateEntity.LIBRARY, dao.readerState()?.route)
        assertEquals(SyntheticFixture.BOOK_ID, dao.readerState()?.activeBookId)
        assertEquals(opened, dao.readerState()?.activeSessionId)
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 55))

        val restored = repository.restore()
        assertEquals(ReaderStateEntity.LIBRARY, restored.state.route)
        assertEquals(opened, restored.state.activeSessionId)
        assertEquals(55, restored.book?.currentCanonicalOffset)
        assertEquals(opened, dao.readerState()?.activeSessionId)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)

        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(opened != dao.readerState()?.activeSessionId)
        assertEquals(2, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0, 55), listOf(55, 55))
    }

    @Test fun sessionlessCheckpointCreatesSessionFromPriorKnownEnd() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        dao.putReaderState(ReaderStateEntity(
            route = ReaderStateEntity.READER,
            activeBookId = SyntheticFixture.BOOK_ID,
            activeSessionId = null,
            updatedAtEpochMs = time
        ))

        assertTrue(repository.checkpointReaderPosition(SyntheticFixture.BOOK_ID, 42))
        assertEquals(42, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        val activeId = requireNotNull(dao.readerState()?.activeSessionId)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)

        val started = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 42))
        assertEquals(activeId, started.sessionId)
        assertEquals(0, started.startCanonicalOffset)
        assertTrue(repository.checkpointReaderPosition(SyntheticFixture.BOOK_ID, 60))
        assertEquals(60, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(60, dao.session(started.sessionId)?.lastCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(60))
    }

    @Test fun backgroundPlaybackSavesEstimateSeparatelyFromSpoilerAnchorAndReopensThere() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val activeId = requireNotNull(dao.readerState()?.activeSessionId)
        repository.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 400)
        val bookmark = repository.addBookmark(SyntheticFixture.BOOK_ID, 200)
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 700, 120, true, time++))
        val saved = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(700, saved.currentCanonicalOffset)
        assertEquals(120, saved.narrationCanonicalOffset)
        assertEquals(120, saved.narrationResumeOffset)
        assertFalse(saved.manualReadingPosition)
        assertEquals(700, dao.session(activeId)?.lastCanonicalOffset)
        assertEquals(0, dao.session(activeId)?.startCanonicalOffset)
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 720, 120, true, time++))
        repository.readerBack(SyntheticFixture.BOOK_ID, 720, 120)
        assertTrue(repository.endActiveSession(SyntheticFixture.BOOK_ID, 720))
        val afterRestart = repository().restore()
        assertEquals(720, afterRestart.book?.currentCanonicalOffset)
        assertEquals(120, afterRestart.book?.narrationResumeOffset)
        assertEquals(720, repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(listOf(bookmark), dao.bookmarks(SyntheticFixture.BOOK_ID))
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0, 720), listOf(720, 720))
    }

    @Test fun pausedHeadsetSkipRestoresDisplayedWordAndSeparateSpoilerBoundary() = runBlocking {
        val repository = repository()
        val id = SyntheticFixture.BOOK_ID
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(id)
        repository.takeVisualReadingPosition(id, 800, 400)
        assertTrue(repository.navigateReaderPosition(id, 650, 370))
        val book = requireNotNull(repository().restore().book)
        assertFalse(book.manualReadingPosition)
        assertEquals(650, book.currentCanonicalOffset)
        assertEquals(370, book.narrationResumeOffset)
        val active = requireNotNull(dao.session(requireNotNull(dao.readerState()?.activeSessionId)))
        assertEquals(650, active.lastCanonicalOffset)
        assertEquals(370, active.narrationCanonicalOffset)
    }

    @Test fun pausedRestorationAndDelayedAudioCannotOverwriteNewerManualReading() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val delayedObservation = time++
        repository.takeVisualReadingPosition(SyntheticFixture.BOOK_ID, 400, 100)
        assertFalse(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 200, 120, true, delayedObservation))
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 200, 120, false, time++))
        assertEquals(400, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(true, dao.book(SyntheticFixture.BOOK_ID)?.manualReadingPosition)
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.narrationResumeOffset)
    }

    @Test fun pausedSnapshotAndReaderBackCannotResetTheSavedListeningPage() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 700, 600, true, time++))
        val sessionId = requireNotNull(dao.readerState()?.activeSessionId)

        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 0, 600, false, time++))
        assertEquals(700, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(700, dao.session(sessionId)?.lastCanonicalOffset)
        repository.readerBack(SyntheticFixture.BOOK_ID, 0, 600)
        assertEquals(ReaderStateEntity.LIBRARY, dao.readerState()?.route)
        assertEquals(700, repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(600, dao.book(SyntheticFixture.BOOK_ID)?.narrationResumeOffset)
    }

    @Test fun explicitNavigationAndPlayingBackwardSeekCanStillReturnToTheBeginning() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 700, 600, true, time++)
        assertTrue(repository.navigateReaderPosition(SyntheticFixture.BOOK_ID, 0))
        assertEquals(0, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 700, 600, true, time++)
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 0, 0, true, time++))
        assertEquals(0, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(0, dao.book(SyntheticFixture.BOOK_ID)?.narrationResumeOffset)
    }

    @Test fun listeningPositionSurvivesClosingAndReopeningTheDatabase() = runBlocking {
        database.close()
        val root = java.nio.file.Files.createTempDirectory("storyglass-listening-restore-").toFile()
        java.io.File(root, "TEMP_README.md").writeText(
            "owner: LibraryRepositoryTest\nshared: no\nPurpose: generated persistent Room restart regression.\n" +
                "Run: StoryGlass JVM tests on local machine, created ${java.time.LocalDate.now()}.\n" +
                "Needed until test exit; cleaned in finally. Costly to recreate: no.\n"
        )
        val path = java.io.File(root, "library.db").absolutePath
        fun openDatabase() = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(), StoryGlassDatabase::class.java, path
        ).allowMainThreadQueries().build()
        try {
            database = openDatabase()
            dao = database.storyGlassDao()
            val original = repository()
            original.seedSyntheticFixture()
            original.openBookFromLibrary(SyntheticFixture.BOOK_ID)
            original.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 400)
            assertTrue(original.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 720, 120, true, time++))
            database.close()
            database = openDatabase()
            dao = database.storyGlassDao()
            val restored = repository().restore()
            assertEquals(720, restored.book?.currentCanonicalOffset)
            assertEquals(120, restored.book?.narrationResumeOffset)
            assertEquals(false, restored.book?.manualReadingPosition)
            assertEquals(720, dao.session(requireNotNull(restored.state.activeSessionId))?.lastCanonicalOffset)
        } finally {
            database.close()
            root.walkBottomUp().forEach { it.delete() }
        }
    }

    @Test fun authoritativePlaybackSupportsBackwardSeeksAndRejectsClosedSessions() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 700, 600, true, time++))
        assertTrue(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 100, 80, true, time++))
        assertEquals(100, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        repository.endActiveSession(SyntheticFixture.BOOK_ID, 100)
        assertFalse(repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 800, 700, true, time++))
        assertEquals(100, repository.restore().book?.currentCanonicalOffset)
        assertEquals(80, repository.restore().book?.narrationResumeOffset)
    }

    @Test fun playbackReadinessAndNewSessionsKeepEstimateSeparateFromConfirmedAnchor() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        repository.checkpointPlaybackPosition(SyntheticFixture.BOOK_ID, 700, 120, true, time++)
        repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 700, 120)
        assertEquals(700, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.narrationResumeOffset)
        repository.endActiveSession(SyntheticFixture.BOOK_ID, 700)
        val resumed = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 700, 120))
        assertEquals(700, resumed.lastCanonicalOffset)
        assertEquals(120, resumed.narrationCanonicalOffset)
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.narrationResumeOffset)
    }

    @Test fun manualReadingPositionStaysAheadOfNarrationAndSurvivesBackStopAndRestore() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)

        assertTrue(repository.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 400))
        val manual = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(400, manual.currentCanonicalOffset)
        assertTrue(manual.manualReadingPosition)
        assertEquals(0, manual.narrationCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(400))

        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 120))
        assertEquals(400, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.narrationCanonicalOffset)
        assertEquals(400, dao.sessions(SyntheticFixture.BOOK_ID).single().lastCanonicalOffset)

        repository.readerBack(SyntheticFixture.BOOK_ID, 120)
        assertEquals(ReaderStateEntity.LIBRARY, dao.readerState()?.route)
        assertEquals(400, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.narrationCanonicalOffset)
        assertTrue(repository.endActiveSession(SyntheticFixture.BOOK_ID, 120))
        val stopped = requireNotNull(dao.sessions(SyntheticFixture.BOOK_ID).single())
        assertEquals(400, stopped.lastCanonicalOffset)
        assertTrue(stopped.endedAtEpochMs != null)

        val restored = repository.restore()
        assertEquals(400, restored.book?.currentCanonicalOffset)
        assertTrue(restored.book?.manualReadingPosition == true)
        assertEquals(120, restored.book?.narrationCanonicalOffset)
        assertNull(restored.state.activeSessionId)
    }

    @Test fun manualPositionRecenterClearsManualModeWithoutStartingAnotherSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(repository.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 400))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 120)
        repository.readerBack(SyntheticFixture.BOOK_ID, 120)
        assertTrue(repository.endActiveSession(SyntheticFixture.BOOK_ID, 120))

        assertTrue(repository.navigateReaderPosition(SyntheticFixture.BOOK_ID, 120))
        val recentered = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(120, recentered.currentCanonicalOffset)
        assertFalse(recentered.manualReadingPosition)
        assertEquals(120, recentered.narrationCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(400))
        assertEquals(
            dao.sessions(SyntheticFixture.BOOK_ID).maxBy { it.sessionRowId }.sessionId,
            dao.readerState()?.activeSessionId
        )
    }

    @Test fun readAheadResumeKeepsAudioReturnAcrossRestartAndConsumesItOnce() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(repository.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 400))
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 120))
        repository.readerBack(SyntheticFixture.BOOK_ID, 120)

        assertEquals(400, repository.prepareReadAheadResume(SyntheticFixture.BOOK_ID, 120))
        val prepared = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(400, prepared.currentCanonicalOffset)
        assertFalse(prepared.manualReadingPosition)
        // Resuming playback catches narration up to the visual position; the
        // prior audio position remains available through readAheadReturnOffset.
        assertEquals(400, prepared.narrationCanonicalOffset)
        assertEquals(120, prepared.readAheadReturnOffset)

        val restored = repository.restore()
        assertEquals(120, restored.book?.readAheadReturnOffset)
        assertEquals(400, restored.book?.currentCanonicalOffset)

        assertTrue(repository.endActiveSession(SyntheticFixture.BOOK_ID, 400))
        requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 400))
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.readAheadReturnOffset)

        assertEquals(120, repository.consumeReadAheadReturn(SyntheticFixture.BOOK_ID))
        assertNull(repository.consumeReadAheadReturn(SyntheticFixture.BOOK_ID))
        assertEquals(120, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertNull(dao.book(SyntheticFixture.BOOK_ID)?.readAheadReturnOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0, 400), listOf(400, 120))
    }

    @Test fun unrelatedJumpClearsReadAheadReturnAndNewManualResumeReplacesIt() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(repository.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 400))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 120)
        repository.readerBack(SyntheticFixture.BOOK_ID, 120)
        assertEquals(400, repository.prepareReadAheadResume(SyntheticFixture.BOOK_ID, 120))

        assertTrue(repository.jump(SyntheticFixture.BOOK_ID, 300) != null)
        assertNull(dao.book(SyntheticFixture.BOOK_ID)?.readAheadReturnOffset)

        assertTrue(repository.checkpointManualReadingPosition(SyntheticFixture.BOOK_ID, 600))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 250)
        assertEquals(600, repository.prepareReadAheadResume(SyntheticFixture.BOOK_ID, 250))
        assertEquals(250, dao.book(SyntheticFixture.BOOK_ID)?.readAheadReturnOffset)
    }

    @Test fun differentBookOpenEndsPriorSessionAndStartsAnother() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        dao.insertBook(BookEntity("second", "Second", 100, 8, 1, SyntheticFixture.VERSION))
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val priorId = requireNotNull(dao.readerState()?.activeSessionId)
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42)
        repository.readerBack(SyntheticFixture.BOOK_ID, 42)

        repository.openBookFromLibrary("second")
        val prior = requireNotNull(dao.session(priorId))
        assertTrue(prior.endedAtEpochMs != null)
        assertEquals(42, prior.lastCanonicalOffset)
        assertEquals("second", dao.readerState()?.activeBookId)
        assertEquals(1, dao.sessions("second").size)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(42))
        assertSessionChain("second", listOf(8), listOf(8))
    }

    @Test fun twelveOpensRetainEverySessionPerBookInDeterministicOrder() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        dao.insertBook(BookEntity("synthetic-second", SyntheticFixture.TITLE, SyntheticFixture.text.length, 0, 0, SyntheticFixture.VERSION))
        repeat(12) {
            repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
            repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, it)
            repository.endActiveSession(SyntheticFixture.BOOK_ID, it)
            repository.readerBack(SyntheticFixture.BOOK_ID, it)
        }
        repeat(12) {
            repository.openBookFromLibrary("synthetic-second")
            repository.ensurePlaybackSession("synthetic-second", it)
            repository.endActiveSession("synthetic-second", it)
            repository.readerBack("synthetic-second", it)
        }
        val firstBookSessions = dao.sessions(SyntheticFixture.BOOK_ID)
        val secondBookSessions = dao.sessions("synthetic-second")
        assertEquals(12, firstBookSessions.size)
        assertEquals(12, secondBookSessions.size)
        assertEquals(12, firstBookSessions.map { it.sessionId }.toSet().size)
        assertEquals(12, secondBookSessions.map { it.sessionId }.toSet().size)
        val expectedStarts = listOf(0, 0) + (1..10).toList()
        val expectedEnds = (0..11).toList()
        assertSessionChain(SyntheticFixture.BOOK_ID, expectedStarts, expectedEnds)
        assertSessionChain("synthetic-second", expectedStarts, expectedEnds)
    }

    @Test fun elevenDistinctOpensExposeEverySessionWithContiguousEndpoints() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repeat(11) { index ->
            repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
            repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, (index + 1) * 10)
            repository.endActiveSession(SyntheticFixture.BOOK_ID, (index + 1) * 10)
            repository.readerBack(SyntheticFixture.BOOK_ID, (index + 1) * 10)
        }
        val retained = dao.sessions(SyntheticFixture.BOOK_ID)
        assertEquals(11, retained.size)
        assertSessionChain(
            SyntheticFixture.BOOK_ID,
            listOf(0) + (10..100 step 10).toList(),
            (10..110 step 10).toList()
        )
    }

    @Test fun activeSessionKeepsImmutableStartAndStoresCheckpointAndEndSeparately() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val opened = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))

        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42))
        val checkpointed = requireNotNull(dao.session(opened.sessionId))
        assertEquals(0, checkpointed.startCanonicalOffset)
        assertEquals(42, checkpointed.lastCanonicalOffset)
        assertEquals(null, checkpointed.endedAtEpochMs)

        assertTrue(repository.endActiveSession(SyntheticFixture.BOOK_ID, 67))
        val ended = requireNotNull(dao.session(opened.sessionId))
        assertEquals(0, ended.startCanonicalOffset)
        assertEquals(67, ended.lastCanonicalOffset)
        assertTrue(ended.endedAtEpochMs != null)
        assertFalse(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 88))
        assertEquals(ended, dao.session(opened.sessionId))
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(67))
    }

    @Test fun exploredCheckpointOnlyRaisesSessionAndLifetimeMaximum() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 40))
        val beforeBook = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        val beforeSession = requireNotNull(dao.session(active.sessionId))

        assertTrue(repository.checkpointExploredPosition(SyntheticFixture.BOOK_ID, 75, active.sessionId))
        assertTrue(repository.checkpointExploredPosition(SyntheticFixture.BOOK_ID, 50, active.sessionId))
        val afterSession = requireNotNull(dao.session(active.sessionId))
        val afterBook = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(75, afterSession.furthestExploredCanonicalOffset)
        assertEquals(beforeSession.startCanonicalOffset, afterSession.startCanonicalOffset)
        assertEquals(beforeSession.lastCanonicalOffset, afterSession.lastCanonicalOffset)
        assertEquals(beforeSession.lastCheckpointAtEpochMs, afterSession.lastCheckpointAtEpochMs)
        assertEquals(beforeSession.narrationCanonicalOffset, afterSession.narrationCanonicalOffset)
        assertEquals(beforeBook.currentCanonicalOffset, afterBook.currentCanonicalOffset)
        assertEquals(beforeBook.narrationCanonicalOffset, afterBook.narrationCanonicalOffset)
        assertEquals(75, repository.lifetimeFurthestExplored(SyntheticFixture.BOOK_ID))
    }

    @Test fun historyJumpStartsSessionAtTargetAndPreservesVisualPositionFromAudioCheckpoints() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val past = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 40))
        assertTrue(repository.endActiveSession(SyntheticFixture.BOOK_ID, 40))
        val immutablePast = requireNotNull(dao.session(past.sessionId))

        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        assertTrue(repository.navigateSessionHistory(SyntheticFixture.BOOK_ID, 10))
        val historyJump = requireNotNull(dao.sessions(SyntheticFixture.BOOK_ID).maxByOrNull { it.sessionRowId })
        assertEquals(10, historyJump.startCanonicalOffset)
        assertEquals(10, historyJump.lastCanonicalOffset)
        assertEquals(40, historyJump.narrationCanonicalOffset)
        assertEquals(immutablePast, dao.session(past.sessionId))
        assertEquals(true, dao.book(SyntheticFixture.BOOK_ID)?.manualReadingPosition)
        assertEquals(10, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertEquals(40, dao.book(SyntheticFixture.BOOK_ID)?.narrationCanonicalOffset)

        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 80))
        val afterAudioCheckpoint = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        assertEquals(10, afterAudioCheckpoint.currentCanonicalOffset)
        assertEquals(80, afterAudioCheckpoint.narrationCanonicalOffset)
        assertEquals(80, dao.session(historyJump.sessionId)?.narrationCanonicalOffset)
    }

    @Test fun visualTakeoverAndExplorationKeepSavedNarrationEndpointIndependent() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        assertTrue(repository.checkpointNarrationPosition(SyntheticFixture.BOOK_ID, 100))

        assertTrue(repository.takeVisualReadingPosition(SyntheticFixture.BOOK_ID, 300, 100))
        val takeover = requireNotNull(dao.session(active.sessionId))
        assertEquals(100, takeover.narrationCanonicalOffset)
        assertEquals(300, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertTrue(repository.checkpointExploredPosition(SyntheticFixture.BOOK_ID, 400, active.sessionId))
        val explored = requireNotNull(dao.session(active.sessionId))
        assertEquals(100, explored.narrationCanonicalOffset)
        assertEquals(400, explored.furthestExploredCanonicalOffset)
        assertEquals(300, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
    }

    @Test fun libraryOpenUsesCurrentOffsetAndStartsNewSessionEvenForSameBook() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val first = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42))

        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val second = requireNotNull(dao.sessions(SyntheticFixture.BOOK_ID).maxByOrNull { it.sessionRowId })
        assertTrue(first.sessionId != second.sessionId)
        assertEquals(42, second.startCanonicalOffset)
        assertEquals(42, second.lastCanonicalOffset)
        assertEquals(2, dao.sessions(SyntheticFixture.BOOK_ID).size)
    }

    @Test fun reopeningFromLibraryStartsANewSessionAtTheSavedVisualPosition() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val first = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42)
        val beforeReopen = requireNotNull(dao.book(SyntheticFixture.BOOK_ID))
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val reopened = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 42))

        assertTrue(first.sessionId != reopened.sessionId)
        assertEquals(42, reopened.lastCanonicalOffset)
        assertEquals(2, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertTrue(dao.book(SyntheticFixture.BOOK_ID)!!.updatedAtEpochMs > beforeReopen.updatedAtEpochMs)
        repository.restore()
        repository.checkpointReaderPosition(SyntheticFixture.BOOK_ID, 42)
        assertEquals(2, dao.sessions(SyntheticFixture.BOOK_ID).size)
    }

    @Test fun staleCheckpointCannotRewriteAnOpenSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 10))
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42))
        val before = requireNotNull(dao.session(active.sessionId))
        time = before.lastCheckpointAtEpochMs - 1

        assertFalse(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 99))
        assertEquals(before, dao.session(active.sessionId))
        assertEquals(42, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
    }

    @Test fun resumeAfterThirtyMinutesKeepsTheSameOpenSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val first = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 10))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42)
        time += LibraryRepository.SESSION_IDLE_TIMEOUT_MS

        val resumed = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 60))
        val continued = requireNotNull(dao.session(first.sessionId))
        assertNull(continued.endedAtEpochMs)
        assertEquals(0, resumed.startCanonicalOffset)
        assertEquals(60, resumed.lastCanonicalOffset)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(60))
    }

    @Test fun visualPositionCheckpointAfterThirtyMinutesKeepsTheSameSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val first = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 10))
        assertTrue(repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42))
        time += LibraryRepository.SESSION_IDLE_TIMEOUT_MS

        assertTrue(repository.checkpointReaderPosition(SyntheticFixture.BOOK_ID, 60))
        val continued = requireNotNull(dao.session(first.sessionId))
        val current = dao.sessions(SyntheticFixture.BOOK_ID).maxBy { it.sessionRowId }
        assertEquals(60, continued.lastCanonicalOffset)
        assertNull(continued.endedAtEpochMs)
        assertEquals(0, current.startCanonicalOffset)
        assertEquals(60, current.lastCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(60))
    }

    @Test fun processRestoreKeepsTheActiveSessionRegardlessOfIdleTime() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 10))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42)
        time += LibraryRepository.SESSION_IDLE_TIMEOUT_MS

        val restored = repository.restore()
        val ended = requireNotNull(dao.session(active.sessionId))
        assertEquals(active.startCanonicalOffset, ended.startCanonicalOffset)
        assertEquals(42, ended.lastCanonicalOffset)
        assertNull(ended.endedAtEpochMs)
        assertEquals(active.sessionId, restored.state.activeSessionId)
        assertEquals(42, restored.book?.currentCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(42))
    }

    @Test fun shortProcessRestoreKeepsTheActiveSessionForResume() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 10))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42)
        time += LibraryRepository.SESSION_IDLE_TIMEOUT_MS - 10

        val restored = repository.restore()
        val resumed = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 60))
        assertEquals(active.sessionId, restored.state.activeSessionId)
        assertEquals(active.sessionId, resumed.sessionId)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertEquals(60, resumed.lastCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(60))
    }

    @Test fun openingAnotherBookClosesPriorSessionAtItsCurrentEndpoint() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        dao.insertBook(BookEntity("second", "Second", 100, 8, 1, SyntheticFixture.VERSION))
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 10))
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 42)
        repository.jump(SyntheticFixture.BOOK_ID, 77)
        repository.openBookFromLibrary("second")
        val ended = requireNotNull(dao.session(active.sessionId))
        assertEquals(active.startCanonicalOffset, ended.startCanonicalOffset)
        assertEquals(77, ended.lastCanonicalOffset)
        assertTrue(ended.endedAtEpochMs != null)
        val seeked = dao.sessions(SyntheticFixture.BOOK_ID).maxByOrNull { it.sessionRowId }
        assertEquals(0, seeked?.startCanonicalOffset)
        assertEquals(77, seeked?.lastCanonicalOffset)
        assertEquals(requireNotNull(seeked).lastCheckpointAtEpochMs, seeked.endedAtEpochMs)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(77))
        assertSessionChain("second", listOf(8), listOf(8))
    }

    @Test fun bookmarksAreIdempotentPerBookAndOrdinaryJumpsReuseTheActiveSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        dao.insertBook(BookEntity("synthetic-second", SyntheticFixture.TITLE, SyntheticFixture.text.length, 0, 0, SyntheticFixture.VERSION))
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val active = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        val first = requireNotNull(repository.addBookmark(SyntheticFixture.BOOK_ID, 33))
        time += 100
        val duplicate = requireNotNull(repository.addBookmark(SyntheticFixture.BOOK_ID, 33))
        val otherBook = requireNotNull(repository.addBookmark("synthetic-second", 33))
        assertEquals(first.bookmarkRowId, duplicate.bookmarkRowId)
        assertEquals(first.createdAtEpochMs, duplicate.createdAtEpochMs)
        assertFalse(first.bookmarkRowId == otherBook.bookmarkRowId)

        requireNotNull(repository.jump(SyntheticFixture.BOOK_ID, first.canonicalOffset))
        assertNull(dao.session(active.sessionId)?.endedAtEpochMs)
        requireNotNull(repository.jump(SyntheticFixture.BOOK_ID, active.startCanonicalOffset))
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertEquals(0, dao.session(active.sessionId)?.lastCanonicalOffset)
        assertEquals(
            dao.sessions(SyntheticFixture.BOOK_ID).maxBy { it.sessionRowId }.sessionId,
            dao.readerState()?.activeSessionId
        )
        repository.deleteBookmark(first.bookmarkRowId)
        assertTrue(dao.bookmarks(SyntheticFixture.BOOK_ID).isEmpty())
        assertEquals(1, dao.bookmarks("synthetic-second").size)
    }

    @Test fun bookmarkToggleAndOffsetBoundUndoAreAtomic() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        val added = repository.toggleBookmark(SyntheticFixture.BOOK_ID, 17)
        assertTrue(added.bookmarked)
        assertEquals(listOf(17), dao.bookmarks(SyntheticFixture.BOOK_ID).map { it.canonicalOffset })
        repository.restoreBookmark(added)
        assertTrue(dao.bookmarks(SyntheticFixture.BOOK_ID).isEmpty())
        repository.toggleBookmark(SyntheticFixture.BOOK_ID, 18)
        assertEquals(listOf(18), dao.bookmarks(SyntheticFixture.BOOK_ID).map { it.canonicalOffset })
    }

    @Test fun progressIsClampedAndInvalidReaderReferencesRepairWithoutLosingSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.checkpoint(SyntheticFixture.BOOK_ID, Int.MAX_VALUE)
        assertEquals(SyntheticFixture.text.length, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        dao.putReaderState(ReaderStateEntity(route = ReaderStateEntity.READER, activeBookId = SyntheticFixture.BOOK_ID, activeSessionId = "missing", updatedAtEpochMs = 0))
        val restored = repository.restore()
        assertEquals(ReaderStateEntity.READER, restored.state.route)
        assertNull(restored.state.activeSessionId)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(SyntheticFixture.text.length))
        assertFalse(BookEntity::class.java.declaredFields.any { field ->
            field.name.contains("page", ignoreCase = true) ||
                field.name.contains("pixel", ignoreCase = true) ||
                field.name.contains("media", ignoreCase = true) ||
                field.name.contains("wordIndex", ignoreCase = true)
        })
    }

    @Test fun zeroToCompleteThenSeekKeepsOneSession() = runBlocking {
        val repository = repository()
        repository.seedSyntheticFixture()
        val length = SyntheticFixture.text.length

        assertTrue(repository.checkpoint(SyntheticFixture.BOOK_ID, Int.MAX_VALUE))
        assertEquals(length, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertTrue(repository.jump(SyntheticFixture.BOOK_ID, 0) != null)

        assertEquals(0, dao.book(SyntheticFixture.BOOK_ID)?.currentCanonicalOffset)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(0))
        val completed = dao.sessions(SyntheticFixture.BOOK_ID).minBy { it.sessionRowId }
        assertNull(completed.endedAtEpochMs)
    }

    @Test fun fileDatabaseReopenRestoresLibraryBackgroundSessionWithContiguousEndpoint() = runBlocking {
        database.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "synthetic-process-reopen.db"
        context.deleteDatabase(name)
        database = Room.databaseBuilder(context, StoryGlassDatabase::class.java, name).allowMainThreadQueries().build()
        dao = database.storyGlassDao()
        val repository = repository()
        repository.seedSyntheticFixture()
        repository.openBookFromLibrary(SyntheticFixture.BOOK_ID)
        val opened = requireNotNull(repository.ensurePlaybackSession(SyntheticFixture.BOOK_ID, 0))
        repository.readerBack(SyntheticFixture.BOOK_ID, 40)
        repository.checkpointActiveSession(SyntheticFixture.BOOK_ID, 50)
        database.close()
        database = Room.databaseBuilder(context, StoryGlassDatabase::class.java, name).allowMainThreadQueries().build()
        dao = database.storyGlassDao()
        val restored = repository().restore()
        assertEquals(ReaderStateEntity.LIBRARY, restored.state.route)
        assertEquals(opened.sessionId, restored.state.activeSessionId)
        assertEquals(50, restored.book?.currentCanonicalOffset)
        assertEquals(1, dao.sessions(SyntheticFixture.BOOK_ID).size)
        assertSessionChain(SyntheticFixture.BOOK_ID, listOf(0), listOf(50))
        database.close()
        context.deleteDatabase(name)
        database = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        dao = database.storyGlassDao()
    }

    @Test fun importedReplacementScalesReadingStateAndDeletesOnlyExactOldBook() = runBlocking {
        val oldBook = BookEntity("old-book", "Same Edition Title", 100, 80, 70, "production-content-addressed-v1")
        val newBook = BookEntity("new-book", "Same Edition Title", 250, 0, 20, "production-content-addressed-v1")
        val unrelated = BookEntity("unrelated-book", "Unrelated", 50, 7, 9, "production-content-addressed-v1")
        dao.insertBook(oldBook)
        dao.insertBook(newBook)
        dao.insertBook(unrelated)
        val oldEdition = importedEdition("1".repeat(64), oldBook)
        val newEdition = importedEdition("2".repeat(64), newBook)
        dao.insertImportedEdition(oldEdition)
        dao.insertImportedEdition(newEdition)
        dao.putAuthenticatedBundle(authenticatedBundle("3".repeat(64), newEdition.editionId))
        dao.insertBookmark(BookmarkEntity(bookId = oldBook.bookId, canonicalOffset = 33, createdAtEpochMs = 101))
        dao.insertBookmark(BookmarkEntity(bookId = oldBook.bookId, canonicalOffset = 100, createdAtEpochMs = 102))
        dao.insertBookmark(BookmarkEntity(bookId = unrelated.bookId, canonicalOffset = 7, createdAtEpochMs = 103))
        repeat(12) { index ->
            dao.insertSession(SessionStartEntity(
                sessionId = "old-session-$index",
                bookId = oldBook.bookId,
                startCanonicalOffset = index * 8,
                startedAtEpochMs = index.toLong(),
                lastCanonicalOffset = if (index == 11) 90 else index * 8,
                furthestExploredCanonicalOffset = if (index == 11) 96 else index * 8,
                narrationCanonicalOffset = if (index == 11) 60 else null
            ))
        }
        dao.putReaderState(ReaderStateEntity(
            route = ReaderStateEntity.READER,
            activeBookId = oldBook.bookId,
            activeSessionId = "old-session-11",
            updatedAtEpochMs = 90
        ))

        assertTrue(dao.replaceImportedBook(oldBook.bookId, newBook.bookId, now = 500))

        assertNull(dao.book(oldBook.bookId))
        assertNull(dao.importedEdition(oldEdition.editionId))
        assertEquals(unrelated, dao.book(unrelated.bookId))
        assertEquals(listOf(7), dao.bookmarks(unrelated.bookId).map { it.canonicalOffset })
        assertEquals(200, dao.book(newBook.bookId)?.currentCanonicalOffset)
        assertEquals(500L, dao.book(newBook.bookId)?.updatedAtEpochMs)
        assertEquals(listOf(250, 82), dao.bookmarks(newBook.bookId).map { it.canonicalOffset })
        assertEquals(12, dao.sessions(newBook.bookId).size)
        assertEquals((11 downTo 0).map { it * 20 }, dao.sessions(newBook.bookId).map { it.startCanonicalOffset })
        val scaledSession = requireNotNull(dao.session("old-session-11"))
        assertEquals(225, scaledSession.lastCanonicalOffset)
        assertEquals(240, scaledSession.furthestExploredCanonicalOffset)
        assertEquals(150, scaledSession.narrationCanonicalOffset)
        assertEquals(ReaderStateEntity.LIBRARY, dao.readerState()?.route)
        assertNull(dao.readerState()?.activeBookId)
        assertNull(dao.readerState()?.activeSessionId)
        assertEquals("3".repeat(64), dao.authenticatedBundle(newEdition.editionId)?.bundleId)
    }

    @Test fun duplicateImportedEditionFillsMissingAuthorWithoutResettingReadingStateOrTimestamp() = runBlocking {
        val bookId = "imported:${"a".repeat(64)}"
        val edition = ImportedEditionEntity(
            editionId = "b".repeat(64), bookId = bookId,
            sourceSha256 = "c".repeat(64), canonicalSha256 = "d".repeat(64),
            extractionProfile = "epub-v1", canonicalLength = 100, paragraphCount = 1,
            sourcePath = "/private/source", canonicalTextPath = "/private/text", importedAtEpochMs = 10L
        )
        dao.publishImportedEdition(BookEntity(bookId, "", 100, 37, 77L, "production-content-addressed-v1"), edition)
        dao.publishImportedEdition(BookEntity(bookId, "Replacement title", 100, 0, 999L,
            "production-content-addressed-v1", "Ada Lovelace"), edition.copy(importedAtEpochMs = 999L))

        val updated = requireNotNull(dao.book(bookId))
        assertEquals("Replacement title", updated.title)
        assertEquals("Ada Lovelace", updated.author)
        assertEquals(37, updated.currentCanonicalOffset)
        assertEquals(77L, updated.updatedAtEpochMs)
        assertEquals(edition, dao.importedEdition(edition.editionId))
    }

    @Test fun shelfProjectsOnlyAuthenticatedAttachmentsWithMatchingProvenance() = runBlocking {
        val book = BookEntity("imported:edition", "Example", 500, 81, 103, "production-content-addressed-v1")
        dao.insertBook(book)
        dao.insertImportedEdition(importedEdition("edition", book))
        suspend fun shelf() = repository().libraryBooks().first().single()
        assertNull(shelf().linkedBibleEditionId)
        dao.putAuthenticatedBundle(AuthenticatedBundleEntity("bundle", "edition", "digest", "signer", "/unused", 120))
        assertNull(shelf().linkedBibleEditionId)
        val provenance = BundleProvenanceEntity("bundle", "other", "sha", "profile", "v1", "v1", "sha")
        dao.putBundleProvenance(provenance)
        assertNull(shelf().linkedBibleEditionId)
        dao.putBundleProvenance(provenance.copy(editionId = "edition"))
        assertEquals("edition", shelf().linkedBibleEditionId)
        assertEquals(book, shelf().book)
    }

    @Test fun libraryProjectionUsesPersistedImportTimesUntilARealReadResumesRecency() = runBlocking {
        val olderRead = BookEntity("older-read", "Older read", 1000, 300, 500, "production-content-addressed-v1",
            lastReadAtEpochMs = 500)
        val firstAddition = BookEntity("fresh-one", "Fresh one", 1000, 0, 0, "production-content-addressed-v1")
        val secondAddition = BookEntity("fresh-two", "Fresh two", 1000, 0, 0, "production-content-addressed-v1")
        dao.insertBook(olderRead)
        dao.insertBook(firstAddition)
        dao.insertBook(secondAddition)
        dao.insertImportedEdition(importedEdition("edition-one", firstAddition).copy(importedAtEpochMs = 900))
        dao.insertImportedEdition(importedEdition("edition-two", secondAddition).copy(importedAtEpochMs = 1000))

        val additions = repository().libraryBooks().first()
        assertEquals(
            listOf("fresh-two", "fresh-one", "older-read"),
            additions.sortedWith(compareByDescending<LibraryBookRow> { it.recencyAtEpochMs }.thenBy { it.book.bookId })
                .map { it.book.bookId }
        )
        assertEquals(900L, additions.single { it.book.bookId == firstAddition.bookId }.recencyAtEpochMs)
        assertEquals(1000L, additions.single { it.book.bookId == secondAddition.bookId }.recencyAtEpochMs)
        assertEquals(firstAddition, additions.single { it.book.bookId == firstAddition.bookId }.book)
        assertEquals(
            listOf("fresh-two", "fresh-one", "older-read"),
            LibraryShelf.arrange(additions.map { row ->
                LibraryBook(row.book.bookId, row.book.title, row.book.author,
                    row.book.currentCanonicalOffset, row.book.canonicalLength,
                    row.recencyAtEpochMs, null, false, "No Story Bible")
            }).shelf.map { it.bookId }
        )
        assertNull(dao.book(firstAddition.bookId)?.lastReadAtEpochMs)
        assertEquals(0, dao.book(firstAddition.bookId)?.currentCanonicalOffset)
        assertTrue(dao.sessions(firstAddition.bookId).isEmpty())

        dao.updateBook(olderRead.copy(updatedAtEpochMs = 1200, lastReadAtEpochMs = 1200))
        val afterReading = repository().libraryBooks().first { rows ->
            rows.single { it.book.bookId == olderRead.bookId }.recencyAtEpochMs == 1200L
        }
        assertEquals("older-read", afterReading.maxBy { it.recencyAtEpochMs }.book.bookId)
        assertEquals(0, dao.book(secondAddition.bookId)?.currentCanonicalOffset)
        assertTrue(dao.sessions(secondAddition.bookId).isEmpty())
    }

    @Test fun persistedImportTimeSurvivesLibraryProjectionReload() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "library-recency-${System.nanoTime()}.db"
        val book = BookEntity("reload-book", "Reload", 1000, 0, 0, "production-content-addressed-v1")
        val edition = importedEdition("reload-edition", book).copy(importedAtEpochMs = 777)
        val firstDatabase = Room.databaseBuilder(context, StoryGlassDatabase::class.java, name)
            .allowMainThreadQueries().build()
        try {
            firstDatabase.storyGlassDao().insertBook(book)
            firstDatabase.storyGlassDao().insertImportedEdition(edition)
        } finally {
            firstDatabase.close()
        }
        val reopened = Room.databaseBuilder(context, StoryGlassDatabase::class.java, name)
            .allowMainThreadQueries().build()
        try {
            val row = reopened.storyGlassDao().observeLibraryBooks().first().single()
            assertEquals(777L, row.importedAtEpochMs)
            assertEquals(777L, row.recencyAtEpochMs)
            assertEquals(0, row.book.currentCanonicalOffset)
            assertNull(row.book.lastReadAtEpochMs)
        } finally {
            reopened.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun exactEditionAuthorBackfillChangesOnlyBlankAuthor() = runBlocking {
        val book = BookEntity("imported:${"e".repeat(64)}", "Folder Metadata", 100, 37, 77L,
            "production-content-addressed-v1")
        val edition = importedEdition("f".repeat(64), book)
        dao.insertBook(book)
        dao.insertImportedEdition(edition)
        dao.insertBookmark(BookmarkEntity(bookId = book.bookId, canonicalOffset = 12, createdAtEpochMs = 5))
        dao.insertSession(SessionStartEntity(sessionId = "author-session", bookId = book.bookId,
            startCanonicalOffset = 19, startedAtEpochMs = 6))
        dao.putReaderState(ReaderStateEntity(route = ReaderStateEntity.READER, activeBookId = book.bookId,
            activeSessionId = "author-session", updatedAtEpochMs = 7))

        assertTrue(dao.backfillImportedAuthorIfBlank(edition.editionId, "  Octavia   Butler  "))
        assertEquals(book.copy(author = "Octavia Butler"), dao.book(book.bookId))
        assertEquals(edition, dao.importedEdition(edition.editionId))
        assertEquals(listOf(12), dao.bookmarks(book.bookId).map { it.canonicalOffset })
        assertEquals(listOf(19), dao.sessions(book.bookId).map { it.startCanonicalOffset })
        assertEquals(book.bookId, dao.readerState()?.activeBookId)
        assertFalse(dao.backfillImportedAuthorIfBlank(edition.editionId, "Wrong Author"))
        assertFalse(dao.backfillImportedAuthorIfBlank("0".repeat(64), "Nobody"))
        assertEquals("Octavia Butler", dao.book(book.bookId)?.author)
    }

    @Test fun exactEditionAuthorBackfillRejectsUnsafeNames() = runBlocking {
        val book = BookEntity("imported:${"1".repeat(64)}", "Title", 10, 0, 1,
            "production-content-addressed-v1")
        val edition = importedEdition("2".repeat(64), book)
        dao.insertBook(book)
        dao.insertImportedEdition(edition)

        listOf("", "Author\u0000Name", "x".repeat(201)).forEach { invalid ->
            assertTrue(runCatching { dao.backfillImportedAuthorIfBlank(edition.editionId, invalid) }.isFailure)
        }
        assertNull(dao.book(book.bookId)?.author)
    }

    @Test fun importedReplacementWithoutAuthenticatedSuccessorBundleIsRejectedAtomically() = runBlocking {
        val oldBook = BookEntity("old-book", "Same Edition Title", 100, 80, 70, "production-content-addressed-v1")
        val newBook = BookEntity("new-book", "Same Edition Title", 250, 0, 20, "production-content-addressed-v1")
        dao.insertBook(oldBook)
        dao.insertBook(newBook)
        dao.insertImportedEdition(importedEdition("1".repeat(64), oldBook))
        dao.insertImportedEdition(importedEdition("2".repeat(64), newBook))
        dao.insertBookmark(BookmarkEntity(bookId = oldBook.bookId, canonicalOffset = 33, createdAtEpochMs = 101))
        dao.putReaderState(ReaderStateEntity(
            route = ReaderStateEntity.READER,
            activeBookId = oldBook.bookId,
            activeSessionId = null,
            updatedAtEpochMs = 90
        ))

        assertFalse(dao.replaceImportedBook(oldBook.bookId, newBook.bookId, now = 500))

        assertEquals(oldBook, dao.book(oldBook.bookId))
        assertEquals(newBook, dao.book(newBook.bookId))
        assertEquals(listOf(33), dao.bookmarks(oldBook.bookId).map { it.canonicalOffset })
        assertEquals(ReaderStateEntity.READER, dao.readerState()?.route)
        assertEquals(oldBook.bookId, dao.readerState()?.activeBookId)
    }

    private fun importedEdition(editionId: String, book: BookEntity) = ImportedEditionEntity(
        editionId = editionId,
        bookId = book.bookId,
        sourceSha256 = editionId,
        canonicalSha256 = editionId,
        extractionProfile = "epub-v1",
        canonicalLength = book.canonicalLength,
        paragraphCount = 1,
        sourcePath = "/private/source/$editionId.epub",
        canonicalTextPath = "/private/canonical/$editionId.txt",
        importedAtEpochMs = 1
    )

    private fun authenticatedBundle(bundleId: String, editionId: String) = AuthenticatedBundleEntity(
        bundleId = bundleId,
        editionId = editionId,
        bundleSha256 = bundleId,
        signerKeyId = "test-signer",
        bundlePath = "/private/bundle/$bundleId.storybundle",
        attachedAtEpochMs = 2
    )
}
