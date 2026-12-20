package com.storyglass.narration.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChapterIndexCodecTest {
    private val identity = EditionIdentity(
        editionId = "e".repeat(64),
        sourceSha256 = "s".repeat(64),
        canonicalSha256 = "c".repeat(64),
        extractionProfile = ImportProfiles.EPUB_TEXT_V1,
        canonicalLength = 40,
        paragraphCount = 4
    )

    @Test fun encodedIndexRoundTripsOnlyForItsBoundEditionAndCanonicalText() {
        val expected = ChapterIndex(listOf(
            EditionChapter(5, "Chapter 1: Dawn"),
            EditionChapter(24, "Chapter 2: Dusk")
        ))
        val encoded = ChapterIndexCodec.encode(identity, expected)

        assertEquals(
            expected.chapters,
            ChapterIndexCodec.decode(encoded, identity.editionId, identity.canonicalSha256, identity.canonicalLength)?.chapters
        )
        assertNull(ChapterIndexCodec.decode(encoded, "f".repeat(64), identity.canonicalSha256, identity.canonicalLength))
        assertNull(ChapterIndexCodec.decode(encoded, identity.editionId, "d".repeat(64), identity.canonicalLength))
        assertNull(ChapterIndexCodec.decode(encoded, identity.editionId, identity.canonicalSha256, 23))
    }

    @Test fun malformedOrTamperedSidecarsFailClosed() {
        val encoded = ChapterIndexCodec.encode(identity, ChapterIndex(listOf(EditionChapter(5, "Chapter 1"))))
        val wrongSchema = encoded.toString(Charsets.UTF_8)
            .replace(ChapterIndexCodec.SCHEMA, "storyglass-chapter-index-v0")
            .toByteArray()
        val invalidOffset = encoded.toString(Charsets.UTF_8)
            .replace("\"canonicalStart\":5", "\"canonicalStart\":-1")
            .toByteArray()

        assertNull(ChapterIndexCodec.decode(wrongSchema, identity.editionId, identity.canonicalSha256, identity.canonicalLength))
        assertNull(ChapterIndexCodec.decode(invalidOffset, identity.editionId, identity.canonicalSha256, identity.canonicalLength))
        assertNull(ChapterIndexCodec.decode("not-json".toByteArray(), identity.editionId, identity.canonicalSha256, identity.canonicalLength))
    }
}
