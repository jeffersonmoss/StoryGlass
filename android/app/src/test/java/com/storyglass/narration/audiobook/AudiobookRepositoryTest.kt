package com.storyglass.narration.audiobook

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AudiobookRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: StoryGlassDatabase
    private val createdRoots = mutableListOf<File>()
    private val editionId = "a".repeat(64)
    private val canonicalSha = "b".repeat(64)
    private val bookId = "imported:$editionId"

    @Before fun setUp() {
        runBlocking {
            database = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java)
                .allowMainThreadQueries().build()
            val dao = database.storyGlassDao()
            dao.insertBook(BookEntity(bookId, "Generated", 100, 0, 1, "production-content-addressed-v1"))
            dao.insertImportedEdition(ImportedEditionEntity(
                editionId, bookId, "c".repeat(64), canonicalSha, "profile", 100, 1,
                "/private/source", "/private/canonical", 1
            ))
        }
    }

    @After fun tearDown() {
        database.close()
        createdRoots.forEach { it.walkBottomUp().forEach(File::delete) }
    }

    @Test fun atomicallyAttachesValidPackageAndKeepsPriorMediaForActivePlayers() = runBlocking {
        val dao = database.storyGlassDao()
        val firstBytes = storyaudio(byteArrayOf(1, 2, 3))
        val firstRepository = repository(firstBytes)
        val first = firstRepository.attach(bookId, URI)
        createdRoots += File(first.storageRootPath)
        val firstValidation = firstRepository.validatedForBook(bookId)
        assertNotNull(firstValidation)
        assertSame(firstValidation, firstRepository.validatedForBook(bookId))
        assertTrue(File(first.storageRootPath).isDirectory)

        val invalid = storyaudio(byteArrayOf(7, 8), manifestCanonicalSha = "d".repeat(64))
        assertTrue(runCatching { repository(invalid).attach(bookId, URI) }.isFailure)
        assertEquals(first, dao.audiobookAttachmentForEdition(editionId))
        assertTrue(File(first.storageRootPath).isDirectory)

        val secondBytes = storyaudio(byteArrayOf(4, 5, 6, 7))
        val second = repository(secondBytes).attach(bookId, URI)
        createdRoots += File(second.storageRootPath)
        assertEquals(second, dao.audiobookAttachmentForEdition(editionId))
        assertTrue(File(first.storageRootPath).isDirectory)
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(
            File(first.storageRootPath, "audio/chapter-01.opus").readBytes()
        ))
        assertNotNull(repository(secondBytes).validatedForBook(bookId))
    }

    @Test fun reconstructedZipPreservesExistingAttachmentIdentityAndPrivateStorage() = runBlocking {
        val audio = byteArrayOf(1, 2, 3)
        val originalBytes = storyaudio(audio, zipComment = "original container")
        val reconstructedBytes = storyaudio(audio, zipComment = "reconstructed container")
        assertFalse(Digests.sha256(originalBytes) == Digests.sha256(reconstructedBytes))
        val original = repository(originalBytes).attach(bookId, URI)
        createdRoots += File(original.storageRootPath)

        val reconstructed = repository(reconstructedBytes).attach(bookId, URI)

        assertEquals(original, reconstructed)
        assertEquals(original, database.storyGlassDao().audiobookAttachmentForEdition(editionId))
        assertNotNull(repository(reconstructedBytes).validatedForBook(bookId))
        assertFalse(File(context.noBackupFilesDir, "audiobooks/${Digests.sha256(reconstructedBytes)}").exists())
    }

    @Test fun matchingManifestStillRejectsMalformedIncomingTrackBeforeIdentityReuse() = runBlocking {
        val audio = byteArrayOf(1, 2, 3)
        val original = repository(storyaudio(audio)).attach(bookId, URI)
        createdRoots += File(original.storageRootPath)
        val malformed = storyaudio(
            byteArrayOf(3, 2, 1), trackSha = Digests.sha256(audio), zipComment = "malformed replacement"
        )

        assertTrue(runCatching { repository(malformed).attach(bookId, URI) }.isFailure)

        assertEquals(original, database.storyGlassDao().audiobookAttachmentForEdition(editionId))
        assertTrue(audio.contentEquals(File(original.storageRootPath, "audio/chapter-01.opus").readBytes()))
    }

    @Test fun matchingManifestDoesNotReuseCorruptedExistingPrivateMedia() = runBlocking {
        val audio = byteArrayOf(1, 2, 3)
        val original = repository(storyaudio(audio, zipComment = "original container")).attach(bookId, URI)
        createdRoots += File(original.storageRootPath)
        File(original.storageRootPath, "audio/chapter-01.opus").writeBytes(byteArrayOf(3, 2, 1))
        val reconstructed = repository(storyaudio(audio, zipComment = "reconstructed container"))
            .attach(bookId, URI)
        createdRoots += File(reconstructed.storageRootPath)

        assertFalse(original.audiobookId == reconstructed.audiobookId)
        assertEquals(reconstructed, database.storyGlassDao().audiobookAttachmentForEdition(editionId))
        assertTrue(audio.contentEquals(File(reconstructed.storageRootPath, "audio/chapter-01.opus").readBytes()))
    }

    @Test fun undeclaredArchiveMemberFailsClosedWithoutDatabaseActivation() = runBlocking {
        val value = storyaudio(byteArrayOf(1), extraMember = true)
        assertTrue(runCatching { repository(value).attach(bookId, URI) }.isFailure)
        assertEquals(null, database.storyGlassDao().audiobookAttachmentForEdition(editionId))
    }

    @Test fun trackDigestIsCheckedDuringAtomicCopyBeforeDatabaseActivation() = runBlocking {
        val value = storyaudio(byteArrayOf(1, 2, 3), trackSha = "e".repeat(64))
        assertTrue(runCatching { repository(value).attach(bookId, URI) }.isFailure)
        assertEquals(null, database.storyGlassDao().audiobookAttachmentForEdition(editionId))
    }

    @Test fun preparedImportDoesNotActivateAndDiscardPreservesPriorAttachment() = runBlocking {
        val dao = database.storyGlassDao()
        val repository = repository(storyaudio(byteArrayOf(1, 2, 3)))
        val prior = repository.attach(bookId, URI)
        createdRoots += File(prior.storageRootPath)

        val nextBytes = storyaudio(byteArrayOf(4, 5, 6, 7))
        val packageFile = File(context.cacheDir, "prepared-audiobook-package.storyaudio").apply { writeBytes(nextBytes) }
        try {
            val prepared = repository.prepareFromFile(requireNotNull(dao.importedEditionForBook(bookId)), packageFile)
            val newRoot = File(prepared.attachment.storageRootPath)
            assertEquals(prior, dao.audiobookAttachmentForEdition(editionId))
            assertTrue(File(prior.storageRootPath).isDirectory)
            assertTrue(newRoot.isDirectory)

            repository.discardPrepared(prepared)

            assertEquals(prior, dao.audiobookAttachmentForEdition(editionId))
            assertTrue(File(prior.storageRootPath).isDirectory)
            assertFalse(newRoot.exists())
        } finally {
            packageFile.delete()
        }
    }

    @Test fun discardingPreparedImportPreservesAnAlreadySharedPublishedRoot() = runBlocking {
        val bytes = storyaudio(byteArrayOf(1, 2, 3))
        val repository = repository(bytes)
        val prior = repository.attach(bookId, URI)
        createdRoots += File(prior.storageRootPath)
        val packageFile = File(context.cacheDir, "shared-audiobook-package.storyaudio").apply { writeBytes(bytes) }
        try {
            val prepared = repository.prepareFromFile(
                requireNotNull(database.storyGlassDao().importedEditionForBook(bookId)), packageFile
            )
            assertEquals(prior.storageRootPath, prepared.attachment.storageRootPath)
            repository.discardPrepared(prepared)
            assertTrue(File(prior.storageRootPath).isDirectory)
            assertEquals(prior, database.storyGlassDao().audiobookAttachmentForEdition(editionId))
        } finally {
            packageFile.delete()
        }
    }

    @Test fun cachedValidationIsDiscardedWhenPrivateMediaMetadataChanges() = runBlocking {
        val repository = repository(storyaudio(byteArrayOf(1, 2, 3)))
        val attachment = repository.attach(bookId, URI)
        createdRoots += File(attachment.storageRootPath)
        assertNotNull(repository.validatedForBook(bookId))
        val media = File(attachment.storageRootPath, "audio/chapter-01.opus")
        val modified = media.lastModified() + 2_000
        media.writeBytes(byteArrayOf(3, 2, 1))
        media.setLastModified(modified)
        assertNull(repository.validatedForBook(bookId))
    }

    @Test fun v2AttachmentPersistsItsDecodedSchema() = runBlocking {
        val repository = repository(storyaudio(byteArrayOf(1, 2, 3), schema = AudiobookCueContract.SCHEMA_V2))
        val attachment = repository.attach(bookId, URI)
        createdRoots += File(attachment.storageRootPath)
        assertEquals(AudiobookCueContract.SCHEMA_V2, attachment.manifestSchemaVersion)
        assertEquals(AudiobookCueContract.SCHEMA_V2,
            requireNotNull(repository.validatedForBook(bookId)).manifest.schemaVersion)
    }

    private fun repository(bytes: ByteArray) = AudiobookRepository(
        context, database.storyGlassDao(), clock = { 10L }, openInput = { bytes.inputStream() }
    )

    private fun storyaudio(
        audio: ByteArray,
        manifestCanonicalSha: String = canonicalSha,
        extraMember: Boolean = false,
        schema: String = AudiobookCueContract.SCHEMA_V1,
        trackSha: String = Digests.sha256(audio),
        zipComment: String? = null
    ): ByteArray {
        val track = AudiobookTrack(
            "chapter-01", "audio/chapter-01.opus", "audio/ogg", trackSha,
            audio.size.toLong(), 1_000, 0, 100
        )
        val cue = AudiobookCue(
            track.trackId, 0, 1_000, 0, 100, "chapter@0", "sentence@0:100",
            if (schema == AudiobookCueContract.SCHEMA_V2) AudiobookCueContract.SOURCE_ASR_CTC_WORD
            else AudiobookCueContract.SOURCE_GENERATED,
            if (schema == AudiobookCueContract.SCHEMA_V2) 731 else 1_000
        )
        val manifest = AudiobookCueManifest(
            editionId, manifestCanonicalSha, 100, listOf(track), listOf(cue), schema
        )
        return ByteArrayOutputStream().use { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zipComment?.let(zip::setComment)
                zip.putNextEntry(ZipEntry("manifest.json")); zip.write(AudiobookCueManifestCodec.encode(manifest)); zip.closeEntry()
                zip.putNextEntry(ZipEntry(track.relativePath)); zip.write(audio); zip.closeEntry()
                if (extraMember) {
                    zip.putNextEntry(ZipEntry("undeclared.bin")); zip.write(byteArrayOf(9)); zip.closeEntry()
                }
            }
            bytes.toByteArray()
        }
    }

    companion object { private val URI = Uri.parse("content://generated.documents/storyaudio") }
}
