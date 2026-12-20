package com.storyglass.narration.audiobook

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.persistence.AudiobookAttachmentEntity
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AudiobookPersistenceTest {
    private lateinit var database: StoryGlassDatabase

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), StoryGlassDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After fun tearDown() = database.close()

    @Test fun attachmentIsEditionScopedReplaceableAndCascadesWithBook() = runBlocking {
        val dao = database.storyGlassDao()
        val editionId = "a".repeat(64)
        val bookId = "imported:$editionId"
        dao.insertBook(BookEntity(bookId, "Book", 100, 25, 1, "production-content-addressed-v1"))
        dao.insertImportedEdition(ImportedEditionEntity(
            editionId, bookId, "b".repeat(64), "c".repeat(64), "profile", 100, 2,
            "/private/source", "/private/canonical", 2
        ))
        val first = attachment("d".repeat(64), editionId, 3)
        val second = attachment("e".repeat(64), editionId, 4).copy(manifestSha256 = "1".repeat(64))
        assertNull(dao.audiobookManifestForBook(bookId))
        dao.activateAudiobookAttachment(first)
        assertEquals(first, dao.audiobookAttachmentForEdition(editionId))
        assertEquals(first.manifestSha256, dao.audiobookManifestForBook(bookId))
        assertNull(dao.audiobookManifestForBook("another-book"))
        dao.activateAudiobookAttachment(second)
        assertEquals(second, dao.audiobookAttachmentForEdition(editionId))
        assertEquals(second.manifestSha256, dao.audiobookManifestForBook(bookId))
        dao.deleteExactBook(bookId)
        assertNull(dao.audiobookAttachmentForEdition(editionId))
        assertNull(dao.audiobookManifestForBook(bookId))
    }

    @Test fun entityUsesSchemaSpecificCueCapacity() {
        fun entity(schema: String) = AudiobookAttachmentEntity(
            "d".repeat(64), "a".repeat(64), "d".repeat(64), "f".repeat(64), schema,
            "/private/audiobooks/dense", 1_000, 1, 300_001, 1
        )
        entity(AudiobookCueContract.SCHEMA_V2)
        assertTrue(runCatching { entity(AudiobookCueContract.SCHEMA_V1) }.isFailure)
    }

    private fun attachment(id: String, editionId: String, at: Long) = AudiobookAttachmentEntity(
        id, editionId, id, "f".repeat(64), AudiobookCueContract.SCHEMA,
        "/private/audiobooks/$id", 1_000, 1, 1, at
    )
}
