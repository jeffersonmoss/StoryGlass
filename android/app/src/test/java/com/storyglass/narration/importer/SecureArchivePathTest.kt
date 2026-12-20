package com.storyglass.narration.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SecureArchivePathTest {
    @Test fun decodesEpubFileReferencesWithoutFormDecoding() {
        assertEquals("OEBPS/Text/Avery Stone - [Harbor Bells 02] (html).htm",
            SecureArchive.resolve("OEBPS/content.opf", "Text/Avery%20Stone%20-%20%5BHarbor%20Bells%2002%5D%20%28html%29.htm"))
        assertEquals("OEBPS/A+B+C.xhtml", SecureArchive.resolve("OEBPS/content.opf", "A+B%2BC.xhtml"))
        assertEquals("OEBPS/café.xhtml", SecureArchive.resolve("OEBPS/content.opf", "caf%C3%A9.xhtml"))
    }

    @Test fun stripsUriSuffixBeforeDecodingAndDecodesOnlyOnce() {
        assertEquals("OEBPS/ch#one?two.xhtml",
            SecureArchive.resolve("OEBPS/content.opf", "ch%23one%3Ftwo.xhtml?ignored=yes#anchor"))
        assertEquals("OEBPS/ch%20one.xhtml", SecureArchive.resolve("OEBPS/content.opf", "ch%2520one.xhtml"))
        assertEquals("OEBPS/Text/ch.xhtml", SecureArchive.resolve("OEBPS/content.opf", "Text/../Text/ch.xhtml#anchor"))
    }

    @Test fun encodedPathsStillCannotEscapeArchiveRootOrUseExternalSchemes() {
        for (path in listOf("%2e%2e/%2e%2e/secret", "Text/%00chapter.xhtml", "bad%2", "bad%GG", "bad%C3%28")) {
            assertThrows(ImportFailure.Malformed::class.java) { SecureArchive.resolve("OEBPS/content.opf", path) }
        }
        for (path in listOf("%2fsecret.xhtml", "%5c%5cserver/share", "https%3A//example.test/book", "//example.test/book")) {
            assertThrows(ImportFailure.Unsupported::class.java) { SecureArchive.resolve("OEBPS/content.opf", path) }
        }
    }
}
