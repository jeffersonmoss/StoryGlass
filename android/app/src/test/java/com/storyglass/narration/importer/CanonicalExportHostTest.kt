package com.storyglass.narration.importer

import com.storyglass.narration.persistence.ImportedEditionEntity
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Explicit, host-only Book Factory bridge. Uses the same parser and writer as Export in the app. */
@RunWith(RobolectricTestRunner::class)
class CanonicalExportHostTest {
    @Test
    fun exportBook() {
        val path = System.getenv("STORYGLASS_EXPORT_SOURCE")
        assumeTrue(!path.isNullOrBlank())
        val source = File(requireNotNull(path))
        val destination = File(requireNotNull(System.getenv("STORYGLASS_EXPORT_DESTINATION")))
        val digest = requireNotNull(System.getenv("STORYGLASS_EXPORT_SHA256"))
        require(source.isAbsolute && source.isFile && source.extension.equals("epub", ignoreCase = true))
        require(destination.isAbsolute && !destination.exists())
        require(digest.matches(Regex("[a-f0-9]{64}")))
        assertEquals(digest, Digests.sha256(source))
        val parsed = EbookParserRouter().parse(StagedBook(source))
        val identity = parsed.identity
        val text = parsed.canonicalText.toByteArray(Charsets.UTF_8)
        assertEquals(digest, identity.sourceSha256)
        assertEquals(identity.canonicalLength, parsed.canonicalText.length)
        assertEquals(identity.canonicalSha256, Digests.sha256(text))
        val edition = ImportedEditionEntity(
            editionId = identity.editionId,
            bookId = "imported:" + identity.editionId,
            sourceSha256 = digest,
            canonicalSha256 = identity.canonicalSha256,
            extractionProfile = identity.extractionProfile,
            canonicalLength = identity.canonicalLength,
            paragraphCount = identity.paragraphCount,
            sourcePath = source.absolutePath,
            canonicalTextPath = "canonical.txt",
            importedAtEpochMs = 0L
        )
        val chapters = ChapterIndexCodec.encode(identity, parsed.chapterIndex)
        val bytes = SafDocumentCoordinator.canonicalPackage(edition, parsed.title, text, chapters)
        Files.write(destination.toPath(), bytes, StandardOpenOption.CREATE_NEW)
    }
}
