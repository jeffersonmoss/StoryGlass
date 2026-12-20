package com.storyglass.narration.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.audiobook.AudiobookCueMap
import com.storyglass.narration.audiobook.AudiobookRepository
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.persistence.BookmarkEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowStatFs

/** Exercise the same document entry point as the library, using only the published example. */
@RunWith(RobolectricTestRunner::class)
class PublicExampleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver = shadowOf(context.contentResolver)

    private fun document(name: String, bytes: ByteArray): Uri {
        val uri = Uri.parse("content://example.documents/").buildUpon().appendPath(name).build()
        resolver.registerInputStreamSupplier(uri) { bytes.inputStream() }
        return uri
    }

    private fun sample(suffix: String) = requireNotNull(
        javaClass.getResourceAsStream("/The Fourth Bell.$suffix")
    ).use { it.readBytes() }

    private fun members(data: ByteArray) = ZipInputStream(data.inputStream()).use { zip ->
        buildMap<String, ByteArray> { while (true) put((zip.nextEntry ?: break).name, zip.readBytes()) }
    }

    @Test fun unchapteredStoriesUseTheTitleAndOnlyAnActualPrefaceUsesFrontMatter() {
        val title = "The Fourth Bell"
        assertEquals(title, ChapterIndex(emptyList()).labelAt(40, title))
        val chapters = ChapterIndex(listOf(EditionChapter(30, "The Harbor")))
        assertEquals("Front matter", chapters.labelAt(29, title))
        assertEquals("The Harbor", chapters.labelAt(30, title))
    }

    @Test fun rawEpubSeparateAttachmentsAndCompleteBookShareOneEdition() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.storyGlassDao()
        val documents = SafDocumentCoordinator(context, dao)
        val files = mutableSetOf<File>()
        // Robolectric returns zero available blocks for an unregistered filesystem.
        val staging = File(context.noBackupFilesDir, "complete-book-staging")
        ShadowStatFs.registerStats(staging, 100_000, 90_000, 90_000)
        try {
            val raw = documents.importBook(document("sample.epub", sample("epub")))
            files += PrivateImportStore(context).editionDirectory(raw.editionId)
            assertEquals(4, raw.paragraphCount)
            assertNull(dao.audiobookAttachmentForEdition(raw.editionId))
            assertNull(dao.authenticatedBundle(raw.editionId))
            val exportUri = Uri.parse("content://example.documents/canonical.zip")
            val exported = ByteArrayOutputStream()
            resolver.registerOutputStream(exportUri, exported)
            documents.exportCanonical(raw.bookId, exportUri)
            val export = members(exported.toByteArray())
            assertEquals(raw.editionId, JSONObject(export.getValue("edition.json").decodeToString()).getString("editionId"))
            val text = export.getValue("canonical.txt").decodeToString()
            assertEquals(raw.canonicalLength, text.length)

            val complete = sample("cb")
            val parts = members(complete)
            documents.attachBundle(raw.bookId, document("b.storybundle", parts.getValue("story-bible.storybundle")))
            documents.attachAudiobook(raw.bookId, document("a.storyaudio", parts.getValue("audiobook.storyaudio")))
            val audio = requireNotNull(AudiobookRepository(context, dao).validatedForBook(raw.bookId))
            files += File(audio.entity.storageRootPath)
            assertEquals(4, audio.manifest.cues.size)
            val map = AudiobookCueMap(audio.manifest, text)
            val bible = requireNotNull(StoryBundleRepository(context, dao).validatedContext(raw.bookId))
            assertEquals(4, bible.facts.size)
            audio.manifest.cues.forEachIndexed { i, cue ->
                val middle = (cue.startMs + cue.endMs) / 2
                assertTrue(map.canonicalAt(0, middle)!!.canonicalOffset in cue.canonicalStart until cue.canonicalEndExclusive)
                assertEquals(i, bible.boundaryMapper.revealSequenceAt(cue.canonicalEndExclusive - 1))
                assertEquals(i + 1, bible.boundaryMapper.revealSequenceAt(cue.canonicalEndExclusive))
            }
            val book = requireNotNull(dao.book(raw.bookId))
            dao.updateBook(book.copy(currentCanonicalOffset = 61, narrationCanonicalOffset = 35,
                manualReadingPosition = true))
            dao.insertBookmark(BookmarkEntity(bookId = raw.bookId, canonicalOffset = 10, createdAtEpochMs = 1L))
            val before = dao.bookmarks(raw.bookId)
            // Some file providers strip the extension. The packer writes the manifest first.
            assertEquals(raw.editionId, documents.importBook(document("download", complete)).editionId)
            val after = requireNotNull(dao.book(raw.bookId))
            assertEquals(61, after.currentCanonicalOffset)
            assertEquals(35, after.narrationCanonicalOffset)
            assertTrue(after.manualReadingPosition)
            assertEquals(before, dao.bookmarks(raw.bookId))
            assertEquals(audio.entity, dao.audiobookAttachmentForEdition(raw.editionId))
            assertEquals(1, dao.importedEditionIds().size)
        } finally {
            ShadowStatFs.unregisterStats(staging)
            db.close()
            files.forEach { it.walkBottomUp().forEach(File::delete) }
        }
    }
}
