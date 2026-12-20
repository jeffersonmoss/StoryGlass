package com.storyglass.narration.importer

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.persistence.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompleteBookMaintenanceTest {
    @Test fun coldCleanupProtectsReferencedAndUnknownFilesAndHonorsZeroReferenceGuard() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        val root = File(context.noBackupFilesDir, "audiobooks").apply { mkdirs() }
        val keep = File(root, "a".repeat(64)).apply { mkdirs(); resolve("track.opus").writeText("generated") }
        val orphan = File(root, "b".repeat(64)).apply { mkdirs(); resolve("track.opus").writeText("generated") }
        val unknown = File(root, "user-material").apply { mkdirs() }
        try {
            CompleteBookMaintenance.cleanOnColdStart(context, db.storyGlassDao())
            assertTrue(orphan.exists())
            val edition = ImportedEditionEntity("a".repeat(64), "fixture-book", "b".repeat(64), "c".repeat(64), "fixture", 10, 1, "/source", "/canonical", 1)
            db.storyGlassDao().insertBook(BookEntity(edition.bookId, "Fixture", 10, 0, 1, "fixture"))
            db.storyGlassDao().insertImportedEdition(edition)
            db.storyGlassDao().activateAudiobookAttachment(AudiobookAttachmentEntity("d".repeat(64), edition.editionId,
                "d".repeat(64), "e".repeat(64), "storyglass-audiobook-cues-v1", keep.absolutePath, 1000, 1, 1, 1))
            CompleteBookMaintenance.cleanOnColdStart(context, db.storyGlassDao())
            assertTrue(keep.resolve("track.opus").exists())
            assertFalse(orphan.exists())
            assertTrue(unknown.exists())
        } finally {
            db.close()
            listOf(keep, orphan, unknown).forEach { it.walkBottomUp().forEach(File::delete) }
        }
    }
}
