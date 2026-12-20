package com.storyglass.narration.importer

import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EpubReadingStartTest {
    private lateinit var directory: File
    @Before fun setup() { directory = kotlin.io.path.createTempDirectory("storyglass-reading-start-tests-").toFile() }
    @After fun close() { directory.walkBottomUp().forEach(File::delete) }

    private fun parse(href: String, guide: String = "", narrative: String = "<h1 id=\"story\">Chapter One</h1><p>Generated narrative.</p>"):
        ParsedEdition {
        val opf = MiniatureEpub.validPackage().replace("</manifest>",
            "<item id=\"front\" href=\"front.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/></manifest>")
            .replace("<spine>", "<spine><itemref idref=\"front\"/>").replace("</package>", "$guide</package>")
        val nav = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="landmarks"><a epub:type="bodymatter" href="$href">Start</a></nav></body></html>"""
        val front = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body epub:type="titlepage"><p>Generated Café</p></body></html>"""
        val chapter = """<html xmlns="http://www.w3.org/1999/xhtml"><body>$narrative</body></html>"""
        val file = MiniatureEpub.create(directory, chapter, mapOf("OPS/front.xhtml" to front.toByteArray(),
            "OPS/nav.xhtml" to nav.toByteArray()), packageDocument = opf)
        return EpubParser().parse(StagedBook(file, "Generated story.epub"))
    }

    @Test fun explicitBodymatterSkipsFrontMatterWithoutChangingCanonicalText() {
        val parsed = parse("chapter.xhtml#story")
        assertEquals(parsed.canonicalText.indexOf("Chapter One"), parsed.readingStartOffset)
        assertTrue(parsed.canonicalText.startsWith("Generated Café"))
    }

    @Test fun exactBlockFragmentCanSkipOpeningMatterWithinSameSpineDocument() {
        val parsed = parse("chapter.xhtml#story", narrative = "<p>Opening note.</p><h1 id=\"story\">Chapter One</h1><p>Generated narrative.</p>")
        assertEquals(parsed.canonicalText.indexOf("Chapter One"), parsed.readingStartOffset)
    }

    @Test fun invalidFragmentAndFrontMatterLandmarkNeverBecomeNarrativeStart() {
        assertNull(parse("chapter.xhtml#absent").readingStartOffset)
        assertNull(parse("front.xhtml").readingStartOffset)
    }

    @Test fun guideTextCoverIsRejectedRatherThanTrustingBrokenHint() {
        val guide = "<guide><reference type=\"text\" href=\"front.xhtml\"/><reference type=\"cover\" href=\"front.xhtml\"/></guide>"
        assertNull(parse("chapter.xhtml#absent", guide).readingStartOffset)
    }
}
