package com.storyglass.narration.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.audiobook.AudiobookRepository
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.persistence.StoryGlassDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Opt-in local import smoke; never connects to a device or uses a live provider. */
@RunWith(RobolectricTestRunner::class)
class HostCompleteBookImportSmokeTest {
    @Test fun authorizedHostPackagesPassActualAndroidValidatorsAndDuplicatePreservesPositions() = runBlocking {
        val directory = System.getenv("STORYGLASS_CB_SMOKE_DIRECTORY")?.let(::File)
        assumeTrue("Opt-in host package directory required", directory?.isDirectory == true)
        val packages = requireNotNull(directory).listFiles().orEmpty().filter { it.extension.equals("cb", true) }
        require(packages.isNotEmpty())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        val created = mutableSetOf<File>()
        try {
            for (source in packages) {
                val importer = CompleteBookImporter(context, db.storyGlassDao(), openInput = { source.inputStream() }, availableBytes = { Long.MAX_VALUE })
                val installed = importer.install(Uri.parse("content://authorized.host.complete.books/${source.name}"))
                created += PrivateImportStore(context).editionDirectory(installed.editionId)
                val audio = requireNotNull(db.storyGlassDao().audiobookAttachmentForEdition(installed.editionId))
                created += File(audio.storageRootPath)
                assertNotNull(StoryBundleRepository(context, db.storyGlassDao()).validatedContext(installed.bookId))
                assertNotNull(AudiobookRepository(context, db.storyGlassDao()).validatedForBook(installed.bookId))
                val book = requireNotNull(db.storyGlassDao().book(installed.bookId))
                val position = minOf(123, book.canonicalLength)
                db.storyGlassDao().updateBook(book.copy(currentCanonicalOffset = position))
                importer.install(Uri.parse("content://authorized.host.complete.books/reimport.cb"))
                assertEquals(position, db.storyGlassDao().book(installed.bookId)!!.currentCanonicalOffset)
            }
            assertEquals(packages.size, db.storyGlassDao().importedEditionIds().size)
        } finally {
            db.close()
            created.forEach { it.walkBottomUp().forEach(File::delete) }
        }
    }
}
