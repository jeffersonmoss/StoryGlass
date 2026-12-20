package com.storyglass.narration.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.audiobook.*
import com.storyglass.narration.bundle.*
import com.storyglass.narration.persistence.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompleteBookImporterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: StoryGlassDatabase
    private lateinit var directory: File
    private lateinit var edition: EditionIdentity
    private lateinit var sourceBytes: ByteArray
    private val bible = "Generated Story Bible, with no real book data.".toByteArray()
    private val uri = Uri.parse("content://generated.complete.books/fixture.cb")
    private val ownedRoots = mutableSetOf<File>()

    @Before fun setup() {
        context.getSharedPreferences("reading-start-v1", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        directory = kotlin.io.path.createTempDirectory("storyglass-complete-book-tests-").toFile()
        val source = MiniatureEpub.create(directory)
        sourceBytes = source.readBytes()
        edition = EpubParser().parse(StagedBook(source, "Fixture.epub")).identity
        ownedRoots += PrivateImportStore(context).editionDirectory(edition.editionId)
    }

    @After fun close() {
        context.getSharedPreferences("reading-start-v1", Context.MODE_PRIVATE).edit().clear().commit()
        db.close()
        ownedRoots.forEach { if (it.exists()) it.walkBottomUp().forEach(File::delete) }
        directory.walkBottomUp().forEach(File::delete)
    }

    private fun importer(bytes: ByteArray, fail: Boolean = false, signedOnly: Boolean = false) = CompleteBookImporter(
        context, db.storyGlassDao(), openInput = { bytes.inputStream() }, clock = { 100L },
        acceptance = if (signedOnly) SignatureRequiredBundleAcceptancePolicy else BuildVariantBundleAcceptancePolicy,
        beforeActivation = { if (fail) error("Generated activation fault") }, availableBytes = { Long.MAX_VALUE }
    )

    @Test fun completeImportActivatesAllComponentsAndDuplicatePreservesReadingState() = runBlocking {
        val bytes = complete()
        val installed = importer(bytes).install(uri)
        val dao = db.storyGlassDao()
        val audio = requireNotNull(dao.audiobookAttachmentForEdition(edition.editionId))
        ownedRoots += File(audio.storageRootPath)
        assertNotNull(StoryBundleRepository(context, dao).validatedContext(installed.bookId))
        assertNotNull(AudiobookRepository(context, dao).validatedForBook(installed.bookId))
        assertTrue(File(installed.sourcePath).readBytes().contentEquals(sourceBytes))
        val book = requireNotNull(dao.book(installed.bookId)).copy(currentCanonicalOffset = 12, updatedAtEpochMs = 99)
        dao.updateBook(book)
        val state = ReaderStateEntity(route = ReaderStateEntity.READER, activeBookId = installed.bookId,
            activeSessionId = null, updatedAtEpochMs = 99)
        dao.putReaderState(state)
        dao.insertBookmark(BookmarkEntity(bookId = installed.bookId, canonicalOffset = 7, createdAtEpochMs = 50))
        dao.insertSession(ReadingSessionEntity(sessionId = "fixture-session", bookId = installed.bookId,
            startCanonicalOffset = 4, startedAtEpochMs = 50, lastCanonicalOffset = 12,
            furthestExploredCanonicalOffset = 15, narrationCanonicalOffset = 9))
        val bookmarks = dao.bookmarks(installed.bookId)
        val sessions = dao.sessions(installed.bookId)
        assertEquals(installed, importer(bytes).install(uri))
        assertEquals(book, dao.book(installed.bookId))
        assertEquals(state, dao.readerState())
        assertEquals(bookmarks, dao.bookmarks(installed.bookId))
        assertEquals(sessions, dao.sessions(installed.bookId))
    }

    @Test fun tamperedMissingExtraAndWrongEditionPackagesNeverPublish() = runBlocking {
        for (bytes in listOf(complete(tamperSource = true), complete(missing = "book"),
            complete(extra = true), complete(wrongEdition = true), complete(wrongBible = true), complete(badAudio = true))) {
            assertTrue(runCatching { importer(bytes).install(uri) }.isFailure)
            assertTrue(db.storyGlassDao().importedEditionIds().isEmpty())
            assertFalse(PrivateImportStore(context).editionDirectory(edition.editionId).exists())
        }
    }

    @Test fun packagesWithUnavailableComponentsKeepBooksAndExistingAttachments() = runBlocking {
        val sparse = zip(mapOf("manifest.json" to manifest(mapOf("book" to sourceBytes)).toString().toByteArray(),
            "book.epub" to sourceBytes))
        val installed = importer(sparse).install(uri)
        assertNull(db.storyGlassDao().authenticatedBundle(edition.editionId))
        assertNull(db.storyGlassDao().audiobookAttachmentForEdition(edition.editionId))
        importer(complete()).install(uri)
        val dao = db.storyGlassDao()
        val bundle = dao.authenticatedBundle(edition.editionId)
        val audio = requireNotNull(dao.audiobookAttachmentForEdition(edition.editionId))
        ownedRoots += File(audio.storageRootPath)
        dao.updateBook(requireNotNull(dao.book(installed.bookId)).copy(currentCanonicalOffset = 10))
        importer(sparse).install(uri)
        assertEquals(10, dao.book(installed.bookId)!!.currentCanonicalOffset)
        assertEquals(bundle, dao.authenticatedBundle(edition.editionId))
        assertEquals(audio, dao.audiobookAttachmentForEdition(edition.editionId))
    }

    @Test fun roomActivationRollsBackInsertedBookWhenBundleIdentityIsWrong() = runBlocking {
        val id = "a".repeat(64)
        val editionEntity = ImportedEditionEntity(id, "imported:$id", "b".repeat(64), "c".repeat(64),
            "profile", 20, 1, "/source", "/canonical", 1)
        val badBundle = AuthenticatedBundleEntity("d".repeat(64), "e".repeat(64), "d".repeat(64), "fixture", "/bundle", 1)
        val badProvenance = BundleProvenanceEntity(badBundle.bundleId, badBundle.editionId, "f".repeat(64), "profile", "v1", "v1", "a".repeat(64))
        assertTrue(runCatching { db.storyGlassDao().publishCompleteBook(
            BookEntity(editionEntity.bookId, "Generated", 20, 0, 1, "fixture"), editionEntity, badBundle, badProvenance, null
        ) }.isFailure)
        assertNull(db.storyGlassDao().book(editionEntity.bookId))
        assertNull(db.storyGlassDao().importedEdition(id))
    }

    @Test fun explicitImportRecencyNeverChangesProgressOrInventsReadingHistory() = runBlocking {
        val installed = importer(complete()).install(uri)
        val dao = db.storyGlassDao()
        ownedRoots += File(requireNotNull(dao.audiobookAttachmentForEdition(edition.editionId)).storageRootPath)
        val book = requireNotNull(dao.book(installed.bookId)).copy(currentCanonicalOffset = 12, narrationCanonicalOffset = 7)
        dao.updateBook(book)
        dao.markImportedBookRecent(book.bookId, 200)
        val updated = requireNotNull(dao.book(book.bookId))
        assertEquals(book.copy(updatedAtEpochMs = 200), updated)
        assertNull(updated.lastReadAtEpochMs)
        assertTrue(dao.sessions(book.bookId).isEmpty())
        assertEquals(200, LibraryBookRow(updated, 100).recencyAtEpochMs)
    }

    @Test fun cancellationAtActivationKeepsCommittedFilesAndAttachments() = runBlocking {
        val bytes = complete()
        lateinit var job: Job
        val importer = CompleteBookImporter(context, db.storyGlassDao(),
            openInput = { bytes.inputStream() }, availableBytes = { Long.MAX_VALUE },
            beforeActivation = { job.cancel() })
        job = launch(start = CoroutineStart.LAZY) { importer.install(uri) }
        job.start()
        job.join()
        val dao = db.storyGlassDao()
        val installed = requireNotNull(dao.importedEdition(edition.editionId))
        val audio = requireNotNull(dao.audiobookAttachmentForEdition(edition.editionId))
        ownedRoots += File(audio.storageRootPath)
        assertTrue(File(installed.sourcePath).isFile)
        assertTrue(File(installed.canonicalTextPath).isFile)
        assertNotNull(StoryBundleRepository(context, dao).validatedContext(installed.bookId))
        assertNotNull(AudiobookRepository(context, dao).validatedForBook(installed.bookId))
    }

    @Test fun rejectedAuthenticationAndFailedActivationLeaveNoNewLibraryOrMedia() = runBlocking {
        assertTrue(runCatching { importer(complete(), signedOnly = true).install(uri) }.isFailure)
        val audioRoot = File(context.noBackupFilesDir, "audiobooks")
        val before = audioRoot.listFiles().orEmpty().map { it.name }.toSet()
        assertTrue(runCatching { importer(complete(), fail = true).install(uri) }.isFailure)
        assertTrue(db.storyGlassDao().importedEditionIds().isEmpty())
        assertEquals(before, audioRoot.listFiles().orEmpty().map { it.name }.toSet())
        assertFalse(PrivateImportStore(context).editionDirectory(edition.editionId).exists())
    }

    @Test fun failedDuplicatePreservesPriorFilesAndPosition() = runBlocking {
        val bytes = complete()
        val installed = importer(bytes).install(uri)
        val dao = db.storyGlassDao()
        val priorAudio = requireNotNull(dao.audiobookAttachmentForEdition(edition.editionId))
        ownedRoots += File(priorAudio.storageRootPath)
        val priorBundle = requireNotNull(dao.authenticatedBundle(edition.editionId))
        val book = requireNotNull(dao.book(installed.bookId)).copy(currentCanonicalOffset = 8)
        dao.updateBook(book)
        assertTrue(runCatching { importer(bytes, fail = true).install(uri) }.isFailure)
        assertEquals(book, dao.book(installed.bookId))
        assertEquals(priorBundle, dao.authenticatedBundle(edition.editionId))
        assertEquals(priorAudio, dao.audiobookAttachmentForEdition(edition.editionId))
        assertTrue(File(priorAudio.storageRootPath).isDirectory)
        assertTrue(File(priorBundle.bundlePath).isFile)
    }

    @Test fun manifestRejectsTraversalUnknownRolesFloatsAndOversizedMembers() {
        val encoded = manifest(components())
        val mutations = listOf<(JSONObject) -> Unit>(
            { it.put("sourceName", "../Fixture.epub") },
            { it.getJSONObject("members").put("unexpected", JSONObject()) },
            { it.getJSONObject("edition").put("canonicalLength", 1.5) },
            { it.getJSONObject("members").getJSONObject("book").put("byteLength", 65L * 1024 * 1024) },
            { it.getJSONObject("members").getJSONObject("book").put("path", "../book.epub") }
        )
        mutations.forEach { mutation ->
            val changed = JSONObject(encoded.toString()).also(mutation)
            assertTrue(runCatching { CompleteBookManifest.decode(changed.toString().toByteArray()) }.isFailure)
        }
    }

    @Test fun archivedResumeIsUsedForNewBookButNeverOverwritesNewerExistingPosition() = runBlocking {
        val components = mapOf("book" to sourceBytes)
        val header = manifest(components).put("readingPosition", JSONObject().put("canonicalOffset", 12)
            .put("narrationCanonicalOffset", 5).put("manualReadingPosition", true))
        val bytes = zip(mapOf("manifest.json" to header.toString().toByteArray(), "book.epub" to sourceBytes))
        val installed = importer(bytes).install(uri)
        val dao = db.storyGlassDao()
        val imported = requireNotNull(dao.book(installed.bookId))
        assertEquals(12, imported.currentCanonicalOffset)
        assertEquals(5, imported.narrationCanonicalOffset)
        assertTrue(imported.manualReadingPosition)
        dao.updateBook(imported.copy(currentCanonicalOffset = 18, narrationCanonicalOffset = 9))
        importer(bytes).install(uri)
        assertEquals(18, dao.book(installed.bookId)!!.currentCanonicalOffset)
        assertEquals(9, dao.book(installed.bookId)!!.narrationCanonicalOffset)
        header.getJSONObject("readingPosition").put("canonicalOffset", edition.canonicalLength + 1)
        assertTrue(runCatching { CompleteBookManifest.decode(header.toString().toByteArray()) }.isFailure)
    }

    @Test fun narrativeStartInitializesNewBookButExplicitZeroResumeWinsDurably() = runBlocking {
        val parts = mapOf("book" to sourceBytes)
        val header = manifest(parts).put("readingStartOffset", 12)
        fun bytes() = zip(mapOf("manifest.json" to header.toString().toByteArray(), "book.epub" to sourceBytes))
        val installed = importer(bytes()).install(uri)
        assertEquals(12, db.storyGlassDao().book(installed.bookId)!!.currentCanonicalOffset)
        assertEquals(12, ReadingStartStore(context).firstOpenOffset(installed))
        // A metadata-only re-import cannot move a deliberate cursor back at zero.
        val book = db.storyGlassDao().book(installed.bookId)!!.copy(currentCanonicalOffset = 0, lastReadAtEpochMs = 110)
        db.storyGlassDao().updateBook(book)
        header.put("readingPosition", JSONObject().put("canonicalOffset", 0)
            .put("narrationCanonicalOffset", 0).put("manualReadingPosition", false))
        importer(bytes()).install(uri)
        assertEquals(book, db.storyGlassDao().book(installed.bookId))
        assertNull(ReadingStartStore(context).firstOpenOffset(installed))
        header.remove("readingPosition")
        importer(bytes()).install(uri)
        assertNull(ReadingStartStore(context).firstOpenOffset(installed))
    }

    @Test fun newExplicitResumeZeroOverridesNarrativeStartAndInvalidStartsFailClosed() = runBlocking {
        val header = manifest(mapOf("book" to sourceBytes)).put("readingStartOffset", 12)
            .put("readingPosition", JSONObject().put("canonicalOffset", 0)
                .put("narrationCanonicalOffset", 0).put("manualReadingPosition", false))
        val installed = importer(zip(mapOf("manifest.json" to header.toString().toByteArray(),
            "book.epub" to sourceBytes))).install(uri)
        assertEquals(0, db.storyGlassDao().book(installed.bookId)!!.currentCanonicalOffset)
        assertNull(ReadingStartStore(context).firstOpenOffset(installed))
        for (invalid in listOf(-1, edition.canonicalLength, edition.canonicalLength + 1, 1.5, JSONObject.NULL)) {
            header.put("readingStartOffset", invalid)
            assertTrue(runCatching { CompleteBookManifest.decode(header.toString().toByteArray()) }.isFailure)
        }
    }

    @Test fun startMetadataRejectsMismatchedCanonicalIdentity() = runBlocking {
        val installed = importer(zip(mapOf("manifest.json" to manifest(mapOf("book" to sourceBytes))
            .put("readingStartOffset", 12).toString().toByteArray(), "book.epub" to sourceBytes))).install(uri)
        assertEquals(12, ReadingStartStore(context).firstOpenOffset(installed))
        assertNull(ReadingStartStore(context).firstOpenOffset(installed.copy(canonicalSha256 = "f".repeat(64))))
        assertNull(ReadingStartStore(context).firstOpenOffset(installed.copy(canonicalLength = installed.canonicalLength + 1)))
    }

    private fun complete(tamperSource: Boolean = false, missing: String? = null, extra: Boolean = false,
        wrongEdition: Boolean = false, wrongBible: Boolean = false, badAudio: Boolean = false): ByteArray {
        val components = components(wrongBible, badAudio)
        val header = manifest(components)
        if (wrongEdition) header.getJSONObject("edition").put("canonicalSha256", "f".repeat(64))
        val members = linkedMapOf("manifest.json" to header.toString().toByteArray())
        components.forEach { (role, bytes) ->
            if (role != missing) members[paths.getValue(role)] = if (role == "book" && tamperSource) bytes + 1 else bytes
        }
        if (extra) members["extra.txt"] = byteArrayOf(1)
        return zip(members)
    }

    private val paths = mapOf("book" to "book.epub", "storyBible" to "story-bible.md",
        "storyBundle" to "story-bible.storybundle", "audiobook" to "audiobook.storyaudio")

    private fun identity() = JSONObject().put("editionId", edition.editionId).put("sourceSha256", edition.sourceSha256)
        .put("canonicalSha256", edition.canonicalSha256).put("extractionProfile", edition.extractionProfile)
        .put("canonicalLength", edition.canonicalLength).put("paragraphCount", edition.paragraphCount)

    private fun manifest(components: Map<String, ByteArray>): JSONObject {
        val entries = JSONObject()
        components.forEach { (role, bytes) -> entries.put(role, JSONObject().put("path", paths.getValue(role))
            .put("sha256", Digests.sha256(bytes)).put("byteLength", bytes.size)) }
        return JSONObject().put("schemaVersion", CompleteBookManifest.SCHEMA).put("edition", identity())
            .put("sourceName", "Fixture.epub").put("members", entries)
    }

    private fun components(wrongBible: Boolean = false, badAudio: Boolean = false): Map<String, ByteArray> {
        val boundaries = """[{"canonicalOffset":0,"revealSequence":1}]""".toByteArray()
        val facts = """[{"revealSequence":1,"text":"Generated fixture fact."}]""".toByteArray()
        val provenance = JSONObject().put("schemaVersion", BundleProvenanceParser.SCHEMA_VERSION).put("edition", identity())
            .put("sourceBibleSha256", Digests.sha256(bible)).put("exportProfile", BundleProvenanceParser.EXPORT_PROFILE)
            .put("bundleSchemaVersion", BundleValidator.SCHEMA_VERSION).toString().toByteArray()
        val payload = linkedMapOf("boundaries.json" to boundaries, "facts.json" to facts, "provenance.json" to provenance)
        val declarations = JSONArray()
        payload.forEach { (name, bytes) -> declarations.put(JSONObject().put("path", name)
            .put("sha256", Digests.sha256(bytes)).put("size", bytes.size)) }
        val bundleManifest = JSONObject().put("schemaVersion", BundleValidator.SCHEMA_VERSION).put("edition", identity())
            .put("signerKeyId", LocalIntegrityBundleMarker.SIGNER_KEY_ID).put("members", declarations)
            .put("boundariesMember", "boundaries.json").put("factsMember", "facts.json")
            .put("provenanceMember", "provenance.json").toString().toByteArray()
        val bundle = zip(linkedMapOf("manifest.json" to bundleManifest, "manifest.sig" to LocalIntegrityBundleMarker.SIGNATURE_BYTES) + payload)
        val sound = byteArrayOf(1, 2, 3, 4)
        val audioManifest = AudiobookCueManifest(edition.editionId, edition.canonicalSha256, edition.canonicalLength,
            listOf(AudiobookTrack("chapter-1", "audio/chapter.opus", "audio/ogg", Digests.sha256(sound),
                sound.size.toLong(), 1000, 0, edition.canonicalLength)),
            listOf(AudiobookCue("chapter-1", 0, 1000, 0, edition.canonicalLength, "chapter@0",
                "sentence@0:${edition.canonicalLength}", AudiobookCueContract.SOURCE_GENERATED, 1000)))
        val audio = zip(mapOf("manifest.json" to AudiobookCueManifestCodec.encode(audioManifest),
            "audio/chapter.opus" to if (badAudio) sound + 9 else sound))
        return linkedMapOf("book" to sourceBytes, "storyBible" to if (wrongBible) bible + 1 else bible,
            "storyBundle" to bundle, "audiobook" to audio)
    }

    private fun zip(members: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { archive -> members.forEach { (name, bytes) ->
            archive.putNextEntry(ZipEntry(name)); archive.write(bytes); archive.closeEntry()
        } }
    }.toByteArray()
}
