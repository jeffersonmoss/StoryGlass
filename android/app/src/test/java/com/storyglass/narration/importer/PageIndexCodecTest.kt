package com.storyglass.narration.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PageIndexCodecTest {
    private val identity = EditionIdentity("a".repeat(64), "b".repeat(64), "c".repeat(64), "profile", 2_000, 10)

    @Test fun `codec binds estimated pages to exact edition`() {
        val original = PageIndex(listOf(EditionPage(0, "1"), EditionPage(1_234, "2")), estimated = true)
        val decoded = requireNotNull(PageIndexCodec.decode(
            PageIndexCodec.encode(identity, original), identity.editionId, identity.canonicalSha256, identity.canonicalLength
        ))
        assertTrue(decoded.estimated)
        assertEquals(original.pages, decoded.pages)
        assertNull(PageIndexCodec.decode(
            PageIndexCodec.encode(identity, original), "d".repeat(64), identity.canonicalSha256, identity.canonicalLength
        ))
    }
}
