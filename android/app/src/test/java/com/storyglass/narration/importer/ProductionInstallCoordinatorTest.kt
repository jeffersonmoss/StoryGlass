package com.storyglass.narration.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProductionInstallCoordinatorTest {
    private lateinit var context: Context
    private lateinit var db: StoryGlassDatabase
    private lateinit var directory: File

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        directory = context.noBackupFilesDir.resolve("generated-production-install-${System.nanoTime()}").apply { mkdirs() }
    }
    @After fun close() { db.close() }

    @Test fun generatedBookOnlyPublishesContentAddressedEditionAndNeverGainsAskFallback() = runBlocking {
        val epub = MiniatureEpub.create(directory)
        val installed = ProductionInstallCoordinator(context, db.storyGlassDao()).install(Uri.fromFile(epub), null,
            ProductionInstallMode.BOOK_ONLY, GeneratedImportAuthorization())
        assertNotNull(db.storyGlassDao().book(installed.bookId))
        assertTrue(File(installed.canonicalTextPath).isFile)
        assertEquals(null, db.storyGlassDao().authenticatedBundle(installed.editionId))
    }

    @Test fun generatedFaultRollsBackOnlyNewBookAndPreservesPriorState() {
        runBlocking {
            val dao = db.storyGlassDao()
            dao.insertBook(BookEntity("preserved", "Preserved", 20, 7, 1, "existing"))
            val epub = MiniatureEpub.create(directory)
            assertTrue(runCatching { ProductionInstallCoordinator(context, dao).install(Uri.fromFile(epub), null,
                ProductionInstallMode.BOOK_ONLY, GeneratedImportAuthorization(GeneratedInstallFault.AFTER_FILES_BEFORE_DATABASE)) }.isFailure)
            assertEquals(7, dao.book("preserved")!!.currentCanonicalOffset)
            assertTrue(dao.importedEditionIds().isEmpty())
            val parsed = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory)))
            assertFalse(PrivateImportStore(context).editionDirectory(parsed.identity.editionId).exists())
            parsed.staged.file.delete()
        }
    }

    @Test fun requiredUnsignedBundleFailsBeforePublishingAndPreservesOtherBook() = runBlocking {
        val dao = db.storyGlassDao()
        dao.insertBook(BookEntity("preserved", "Preserved", 20, 9, 1, "existing"))
        val epub = MiniatureEpub.create(directory)
        val unsigned = directory.resolve("generated-unsigned.bundle").apply { writeText("generated unsigned material") }
        assertTrue(runCatching { ProductionInstallCoordinator(context, dao).install(Uri.fromFile(epub), Uri.fromFile(unsigned),
            ProductionInstallMode.BOOK_WITH_BUNDLE_REQUIRED, GeneratedImportAuthorization()) }.isFailure)
        assertEquals(9, dao.book("preserved")!!.currentCanonicalOffset)
        assertTrue(dao.importedEditionIds().isEmpty())
    }
}
