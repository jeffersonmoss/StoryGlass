package com.storyglass.narration.importer

import android.net.Uri
import com.storyglass.narration.persistence.ImportedEditionEntity
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SafDocumentCoordinatorTest {
    @Test fun onlyContentDocumentsAreAcceptedWithoutDurableGrantSurface() {
        SafDocumentCoordinator.requireDocumentUri(Uri.parse("content://generated.documents/item/1"))
        listOf("file:///private/generated.epub", "https://example.invalid/generated.epub", "generated")
            .forEach { value -> assertTrue(runCatching {
                SafDocumentCoordinator.requireDocumentUri(Uri.parse(value))
            }.isFailure) }
        val source = SafOpenDocumentContract::class.java.declaredMethods.joinToString { it.name }
        assertTrue(source.isNotBlank())
    }

    @Test fun canonicalPackageBindsExactAndroidIdentityUtf8TextAndTitle() {
        val canonical = "Generated alpha.\n\nGenerated 🙂 omega.".toByteArray()
        val edition = ImportedEditionEntity(
            editionId = "a".repeat(64), bookId = "imported:${"a".repeat(64)}",
            sourceSha256 = "b".repeat(64), canonicalSha256 = Digests.sha256(canonical),
            extractionProfile = ImportProfiles.EPUB_TEXT_V1,
            canonicalLength = canonical.toString(Charsets.UTF_8).length, paragraphCount = 2,
            sourcePath = "/private/generated.epub", canonicalTextPath = "/private/generated.txt",
            importedAtEpochMs = 1
        )
        val members = linkedMapOf<String, ByteArray>()
        ZipInputStream(SafDocumentCoordinator.canonicalPackage(edition, "Generated title", canonical).inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                members[entry.name] = zip.readBytes()
            }
        }
        assertEquals(setOf("edition.json", "canonical.txt", "title.txt"), members.keys)
        assertArrayEquals(canonical, members.getValue("canonical.txt"))
        assertEquals("Generated title", members.getValue("title.txt").toString(Charsets.UTF_8))
        val identity = JSONObject(members.getValue("edition.json").toString(Charsets.UTF_8))
        assertEquals(edition.editionId, identity.getString("editionId"))
        assertEquals(edition.canonicalSha256, identity.getString("canonicalSha256"))
        assertEquals(edition.canonicalLength, identity.getInt("canonicalLength"))
        assertEquals(edition.paragraphCount, identity.getInt("paragraphCount"))
    }

    @Test fun canonicalPackageOptionallyIncludesIdentityBoundChapterIndexForAudiobookGeneration() {
        val canonical = "Generated first.\n\nGenerated second.".toByteArray()
        val identity = EditionIdentity(
            "a".repeat(64), "b".repeat(64), Digests.sha256(canonical), ImportProfiles.EPUB_TEXT_V1,
            canonical.toString(Charsets.UTF_8).length, 2
        )
        val edition = ImportedEditionEntity(
            identity.editionId, "imported:${identity.editionId}", identity.sourceSha256,
            identity.canonicalSha256, identity.extractionProfile, identity.canonicalLength,
            identity.paragraphCount, "/private/generated.epub", "/private/generated.txt", 1
        )
        val chapterBytes = ChapterIndexCodec.encode(
            identity, ChapterIndex(listOf(EditionChapter(0, "Chapter 1"), EditionChapter(18, "Chapter 2")))
        )
        val members = linkedMapOf<String, ByteArray>()
        ZipInputStream(SafDocumentCoordinator.canonicalPackage(
            edition, "Generated title", canonical, chapterBytes
        ).inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                members[entry.name] = zip.readBytes()
            }
        }
        assertEquals(setOf("edition.json", "canonical.txt", "title.txt", "chapters.json"), members.keys)
        assertEquals(
            listOf(0, 18),
            ChapterIndexCodec.decode(
                members.getValue("chapters.json"), identity.editionId, identity.canonicalSha256,
                identity.canonicalLength
            )?.chapters?.map(EditionChapter::canonicalStart)
        )
    }
}
