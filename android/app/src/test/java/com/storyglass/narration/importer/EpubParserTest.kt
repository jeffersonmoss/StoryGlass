package com.storyglass.narration.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EpubParserTest {
    private val minimalDoctype = "<!DOCTYPE html>"
    private val xhtml11Doctype = "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">"

    @Test fun generatedEpubCanonicalizesNfcWhitespaceAndBindsCompleteIdentity() {
        val directory = Files.createTempDirectory("storyglass-generated-epub").toFile()
        val parsed = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory)))
        assertEquals("Café lantern.\n\nSecond paragraph.", parsed.canonicalText)
        assertEquals(parsed.canonicalText.length, parsed.identity.canonicalLength)
        assertEquals(2, parsed.identity.paragraphCount)
        assertEquals(64, parsed.identity.sourceSha256.length)
        assertEquals(64, parsed.identity.canonicalSha256.length)
        assertEquals(64, parsed.identity.editionId.length)
        assertEquals(ImportProfiles.EPUB_TEXT_V1, parsed.identity.extractionProfile)
    }

    @Test fun visualItalicsUseOriginalCssAndKeepCanonicalIdentityAndOffsets() {
        val directory = Files.createTempDirectory("storyglass-epub-visual-italics").toFile()
        try {
            val source = MiniatureEpub.create(directory,
                xhtml = """<?xml version="1.0"?>
                    <html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="local.css"/></head>
                    <body><p>😀 Café <span class="voice"> society <span style="font-style: normal">neutral</span> whispers </span> end.</p>
                    <p><em>Direct thought</em> after.</p></body></html>""".trimIndent(),
                extra = mapOf("OPS/local.css" to ".voice { font-style: italic; }".toByteArray()))
            val plain = EpubParser().parse(StagedEpub(source))
            val styled = EpubParser().parse(StagedEpub(source), captureItalics = true)
            assertEquals(plain.identity, styled.identity)
            assertEquals(plain.canonicalText, styled.canonicalText)
            assertEquals(listOf("society", "whispers", "Direct thought"), styled.italicSpans.map {
                styled.canonicalText.substring(it.start, it.endExclusive)
            })
            assertEquals(styled.canonicalText.indexOf("society"), styled.italicSpans.first().start)
            assertEquals(emptyList<CanonicalItalicSpan>(), plain.italicSpans)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun epubCreatorMetadataIsExposedAsBoundedAuthor() {
        val directory = Files.createTempDirectory("storyglass-epub-author").toFile()
        val packageDocument = MiniatureEpub.validPackage().replace(
            "<dc:title>Generated Café</dc:title>",
            "<dc:title>Generated Café</dc:title><dc:creator>  Ada\u00a0Lovelace  </dc:creator><dc:creator>Grace Hopper</dc:creator>"
        )
        val parsed = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, packageDocument = packageDocument)))
        assertEquals("Ada Lovelace; Grace Hopper", parsed.author)
    }

    @Test fun invertedAuthorBecomesNaturalMetadataWithoutRewritingSourceOrCanonicalProse() {
        val directory = Files.createTempDirectory("storyglass-natural-author").toFile()
        val document = MiniatureEpub.validPackage().replace("<dc:title>Generated Café</dc:title>",
            "<dc:title>Generated Café</dc:title><dc:creator>Gentle, Mary</dc:creator>")
        val source = MiniatureEpub.create(directory, packageDocument = document)
        val before = source.readBytes()
        val parsed = EpubParser().parse(StagedEpub(source))
        assertEquals("Mary Gentle", parsed.author)
        assertEquals("Café lantern.\n\nSecond paragraph.", parsed.canonicalText)
        assertEquals(Digests.sha256(source), parsed.identity.sourceSha256)
        org.junit.Assert.assertArrayEquals(before, source.readBytes())
    }

    @Test fun sourceDigestChangesEditionEvenWhenCanonicalTextMatches() {
        val directory = Files.createTempDirectory("storyglass-generated-editions").toFile()
        val first = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory)))
        val second = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, extra = mapOf("OPS/local.css" to "p{}".toByteArray()))))
        assertEquals(first.identity.canonicalSha256, second.identity.canonicalSha256)
        assertNotEquals(first.identity.sourceSha256, second.identity.sourceSha256)
        assertNotEquals(first.identity.editionId, second.identity.editionId)
    }

    @Test fun epubThreeNavigationLabelsBindToExactCanonicalDocumentStarts() {
        val directory = Files.createTempDirectory("storyglass-epub3-chapters").toFile()
        val packageDocument = """<?xml version="1.0"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Generated chapters</dc:title></metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="front" href="text/front.xhtml" media-type="application/xhtml+xml"/>
                <item id="one" href="text/one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="text/two.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="front"/><itemref idref="one"/><itemref idref="two"/></spine>
            </package>""".trimIndent()
        val nav = """<?xml version="1.0"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body><nav epub:type="toc"><ol>
                <li><a href="text/one.xhtml">  1.   Dawn  </a></li>
                <li><a href="text/two.xhtml">2. Dusk</a></li>
              </ol></nav></body>
            </html>""".trimIndent()
        val epub = chapterEpub(directory, packageDocument, mapOf(
            "OPS/nav.xhtml" to nav,
            "OPS/text/front.xhtml" to xhtml("Front matter."),
            "OPS/text/one.xhtml" to xhtml("1. Dawn", "First body."),
            "OPS/text/two.xhtml" to xhtml("2. Dusk", "Second body.")
        ))

        val parsed = EpubParser().parse(StagedEpub(epub))
        val firstStart = parsed.canonicalText.indexOf("1. Dawn")
        val secondStart = parsed.canonicalText.indexOf("2. Dusk")
        assertEquals(
            listOf(EditionChapter(firstStart, "1. Dawn"), EditionChapter(secondStart, "2. Dusk")),
            parsed.chapterIndex.chapters
        )
        assertEquals(null, parsed.chapterIndex.at(0))
        assertEquals(null, parsed.chapterIndex.at(firstStart - 1))
        assertEquals("1. Dawn", parsed.chapterIndex.at(firstStart)?.label)
        assertEquals("1. Dawn", parsed.chapterIndex.at(secondStart - 1)?.label)
        assertEquals("2. Dusk", parsed.chapterIndex.at(secondStart)?.label)
        assertEquals("2. Dusk", parsed.chapterIndex.at(parsed.canonicalText.length)?.label)
    }

    @Test fun epubTwoNcxFragmentTargetsMapToContainingCanonicalDocuments() {
        val directory = Files.createTempDirectory("storyglass-epub2-chapters").toFile()
        val packageDocument = """<?xml version="1.0"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Generated NCX chapters</dc:title></metadata>
              <manifest>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="front" href="text/front.xhtml" media-type="application/xhtml+xml"/>
                <item id="one" href="text/one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="text/two.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine toc="ncx"><itemref idref="front"/><itemref idref="one"/><itemref idref="two"/></spine>
            </package>""".trimIndent()
        val ncx = """<?xml version="1.0"?>
            <!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN"
              "http://www.daisy.org/z3986/2005/ncx-2005-1.dtd">
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>
              <navPoint id="one"><navLabel><text>Chapter 1: One</text></navLabel><content src="text/one.xhtml#start"/></navPoint>
              <navPoint id="two"><navLabel><text>Chapter 2: Two</text></navLabel><content src="text/two.xhtml#text"/></navPoint>
            </navMap></ncx>""".trimIndent()
        val epub = chapterEpub(directory, packageDocument, mapOf(
            "OPS/toc.ncx" to ncx,
            "OPS/text/front.xhtml" to xhtml("Front matter."),
            "OPS/text/one.xhtml" to xhtml("Chapter 1: One", "First body."),
            "OPS/text/two.xhtml" to xhtml("Chapter 2: Two", "Second body.")
        ))

        val parsed = EpubParser().parse(StagedEpub(epub))
        assertEquals(
            listOf(
                EditionChapter(parsed.canonicalText.indexOf("Chapter 1: One"), "Chapter 1: One"),
                EditionChapter(parsed.canonicalText.indexOf("Chapter 2: Two"), "Chapter 2: Two")
            ),
            parsed.chapterIndex.chapters
        )
    }

    @Test fun exactStandardNcxDoctypeAlsoAcceptsSingleQuotesWithoutResolvingIt() {
        val bytes = """<?xml version='1.0' encoding='UTF-8'?>
            <!DOCTYPE ncx PUBLIC '-//NISO//DTD ncx 2005-1//EN' 'http://www.daisy.org/z3986/2005/ncx-2005-1.dtd'>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap/></ncx>
        """.trimIndent().toByteArray()
        val parser = StrictXml.ncxParser(bytes)
        var sawNcx = false
        while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "ncx") sawNcx = true
            StrictXml.run { parser.nextStrict() }
        }
        assertTrue(sawNcx)
    }

    @Test fun standardNcxWithUtf8BomIsParsedWithoutResolvingItsDtd() {
        val bytes = ("\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n" +
            "<!DOCTYPE ncx PUBLIC \"-//NISO//DTD ncx 2005-1//EN\" \"http://www.daisy.org/z3986/2005/ncx-2005-1.dtd\">\r\n" +
            "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\"><navMap/></ncx>").toByteArray()
        val parser = StrictXml.ncxParser(bytes)
        var sawNcx = false
        while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "ncx") sawNcx = true
            StrictXml.run { parser.nextStrict() }
        }
        assertTrue(sawNcx)
        val unsafe = ("\uFEFF<!DOCTYPE ncx [<!ENTITY x SYSTEM 'file:///etc/passwd'>]>" +
            "<ncx>&x;</ncx>").toByteArray()
        try {
            StrictXml.ncxParser(unsafe)
            fail("Unapproved entity declarations must remain rejected")
        } catch (_: ImportFailure.Malformed) { }
    }

    @Test fun conventionalExplicitDirectoriesDoNotChangeParsedContent() {
        val directory = Files.createTempDirectory("storyglass-directory-entry-epub").toFile()
        val plain = MiniatureEpub.create(directory)
        val withDirectories = directory.resolve("generated-with-directories.epub")
        ZipFile(plain).use { source ->
            ZipOutputStream(withDirectories.outputStream()).use { output ->
                listOf("META-INF/", "OPS/").forEach { name ->
                    output.putNextEntry(ZipEntry(name))
                    output.closeEntry()
                }
                source.entries().asSequence().forEach { entry ->
                    output.putNextEntry(ZipEntry(entry.name))
                    output.write(source.getInputStream(entry).use { it.readBytes() })
                    output.closeEntry()
                }
            }
        }
        val expected = EpubParser().parse(StagedEpub(plain))
        val actual = EpubParser().parse(StagedEpub(withDirectories))
        assertEquals(expected.canonicalText, actual.canonicalText)
        assertEquals(expected.identity.canonicalSha256, actual.identity.canonicalSha256)
        assertNotEquals(expected.identity.sourceSha256, actual.identity.sourceSha256)
    }

    @Test fun traversalRemoteResourceDoctypeAndEncryptionFailClosed() {
        val directory = Files.createTempDirectory("storyglass-rejected-epub").toFile()
        val remote = MiniatureEpub.create(directory, """<html xmlns="http://www.w3.org/1999/xhtml"><body><p><img src="https://invalid.example/x"/>Text</p></body></html>""")
        assertTrue(runCatching { EpubParser().parse(StagedEpub(remote)) }.exceptionOrNull() is ImportFailure.Unsupported)
        val docType = MiniatureEpub.create(directory, """<!DOCTYPE html [<!ENTITY x "bad">]><html xmlns="http://www.w3.org/1999/xhtml"><body><p>&x;</p></body></html>""")
        assertTrue(runCatching { EpubParser().parse(StagedEpub(docType)) }.exceptionOrNull() is ImportFailure.Malformed)
        val encrypted = MiniatureEpub.create(directory, extra = mapOf("META-INF/encryption.xml" to "<x/>".toByteArray()))
        assertTrue(runCatching { EpubParser().parse(StagedEpub(encrypted)) }.exceptionOrNull() is ImportFailure.Unsupported)
    }

    @Test fun properlyNestedSvgIsOpaqueWhileAdjacentXhtmlAndExistingIgnoredContentRemainStable() {
        val directory = Files.createTempDirectory("storyglass-svg-opaque").toFile()
        val xhtml = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body>
            <p>Before <script>script secret</script><svg xmlns="http://www.w3.org/2000/svg"><g><svg><text>svg secret</text></svg></g></svg> after <style>style secret</style><math>math secret</math> tail.</p>
            <p>Second paragraph.</p></body></html>""".trimIndent()
        val parsed = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, xhtml)))
        assertEquals("Before after tail.\n\nSecond paragraph.", parsed.canonicalText)
        assertTrue("secret" !in parsed.canonicalText)
    }

    @Test fun standaloneSvgChildrenAndAllOtherForeignNamespacesRemainRejected() {
        val directory = Files.createTempDirectory("storyglass-svg-boundary").toFile()
        val rejected = listOf(
            """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:svg="http://www.w3.org/2000/svg"><body><p>Before<svg:image/>after</p></body></html>""",
            """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before<math xmlns="http://www.w3.org/1998/Math/MathML">hidden</math>after</p></body></html>""",
            """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before<svg xmlns="http://www.w3.org/2000/svg"><g xmlns="urn:foreign"/></svg>after</p></body></html>""",
            """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before<x xmlns="urn:foreign"/>after</p></body></html>"""
        )
        rejected.forEach { assertMalformed(directory, it) }
    }

    @Test fun remoteResourceSchemesInsideSvgRemainRejected() {
        val directory = Files.createTempDirectory("storyglass-svg-resources").toFile()
        val remote = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before<svg xmlns="http://www.w3.org/2000/svg"><image href="https://invalid.example/generated"/></svg>after</p></body></html>"""
        val networkPath = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before<svg xmlns="http://www.w3.org/2000/svg"><image src="//invalid.example/generated"/></svg>after</p></body></html>"""
        for (xhtml in listOf(remote, networkPath)) {
            assertTrue(runCatching { EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, xhtml))) }.exceptionOrNull() is ImportFailure.Unsupported)
        }
    }

    @Test fun schemeQualifiedUnnamespacedXhtmlAnchorHrefIsInertAndDoesNotChangeCanonicalText() {
        val directory = Files.createTempDirectory("storyglass-inert-anchor-href").toFile()
        val baseline = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before <a>first link</a> and <a>second link</a> after.</p></body></html>"""
        val linked = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before <a href="http://invalid.example/generated">first link</a> and <a href="kindle:pos:generated">second link</a> after.</p></body></html>"""
        val expected = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, baseline)))
        val actual = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, linked)))
        assertEquals("Before first link and second link after.", actual.canonicalText)
        assertEquals(expected.canonicalText, actual.canonicalText)
        assertEquals(expected.identity.canonicalSha256, actual.identity.canonicalSha256)
        assertNotEquals(expected.identity.sourceSha256, actual.identity.sourceSha256)
    }

    @Test fun everyNonInertSchemeQualifiedOrProtocolRelativeResourceRemainsRejected() {
        val directory = Files.createTempDirectory("storyglass-anchor-resource-boundary").toFile()
        val rejected = listOf(
            """<a href="//invalid.example/generated">link</a>""",
            """<a xmlns:xlink="http://www.w3.org/1999/xlink" xlink:href="https://invalid.example/generated">link</a>""",
            """<span href="https://invalid.example/generated">text</span>""",
            """<img src="https://invalid.example/generated"/>""",
            """<video poster="kindle:generated">text</video>""",
            """<object data="http://invalid.example/generated">text</object>"""
        )
        rejected.forEach { element ->
            val xhtml = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Before $element after.</p></body></html>"""
            assertTrue(runCatching { EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, xhtml))) }.exceptionOrNull() is ImportFailure.Unsupported)
        }
    }

    @Test fun exactObservedXhtmlPrologDeclarationsAreSanitizedWithoutChangingCanonicalText() {
        val directory = Files.createTempDirectory("storyglass-approved-xhtml-doctype").toFile()
        val plain = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory)))
        for (declaration in listOf(minimalDoctype, xhtml11Doctype)) {
            val xhtml = "<?xml version=\"1.0\"?>\n$declaration\n" + MiniatureEpub.validXhtml().substringAfter("?>")
            val parsed = EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, xhtml)))
            assertEquals(plain.canonicalText, parsed.canonicalText)
            assertEquals(plain.identity.canonicalSha256, parsed.identity.canonicalSha256)
            assertNotEquals(plain.identity.sourceSha256, parsed.identity.sourceSha256)
            assertNotEquals(plain.identity.editionId, parsed.identity.editionId)
        }
    }

    @Test fun xhtmlDoctypeWhitelistIsExactSingleAndPrologOnly() {
        val directory = Files.createTempDirectory("storyglass-adversarial-xhtml-doctype").toFile()
        val root = MiniatureEpub.validXhtml().substringAfter("?>")
        val rejected = listOf(
            "<?xml version=\"1.0\"?>${minimalDoctype.replace("html", "HTML")}$root",
            "<?xml version=\"1.0\"?><!DOCTYPE  html>$root",
            "<?xml version=\"1.0\"?><!doctype html>$root",
            "<?xml version=\"1.0\"?><!DOCTYPE html SYSTEM \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">$root",
            "<?xml version=\"1.0\"?><!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"https://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">$root",
            "<?xml version=\"1.0\"?><!DOCTYPE html [<!ENTITY x \"bad\">]>$root",
            "<?xml version=\"1.0\"?>$minimalDoctype$minimalDoctype$root",
            "<?xml version=\"1.0\"?><!--before-->$minimalDoctype$root",
            "<?xml version=\"1.0\"?><!DOCTYPE html$root",
            "<?xml version=\"1.0\"?>$root$minimalDoctype"
        )
        rejected.forEach { assertMalformed(directory, it) }
    }

    @Test fun legacyXhtmlWithEncodedChapterNamesAndStandardEntitiesParsesWithoutExternalDtd() {
        val directory = Files.createTempDirectory("storyglass-legacy-xhtml-entities").toFile()
        val body = "<?xml version=\"1.0\"?>\n" + xhtml11Doctype.replace(" \"http", "\r\n  \"http") +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Before&nbsp;after.</p>" +
            "<p>soft&shy;hyphen &eacute;.</p><p><![CDATA[Keep &nbsp; literal.]]></p></body></html>"
        val packageDocument = MiniatureEpub.validPackage().replace("href=\"chapter.xhtml\"", "href=\"chapter%20one.xhtml\"")
        val epub = MiniatureEpub.create(directory, packageDocument = packageDocument,
            extra = mapOf("OPS/chapter one.xhtml" to body.toByteArray()))
        val parsed = EpubParser().parse(StagedEpub(epub))
        assertEquals("Before after.\n\nsoft\u00adhyphen é.\n\nKeep &nbsp; literal.", parsed.canonicalText)
        assertMalformed(directory, body.replace("&nbsp;", "&unknownStoryGlassEntity;"))
    }

    @Test fun metadataDoctypesAndEntityReferencesRemainRejected() {
        val directory = Files.createTempDirectory("storyglass-metadata-doctype").toFile()
        val container = minimalDoctype + MiniatureEpub.validContainer()
        assertMalformed(directory, MiniatureEpub.validXhtml(), container = container)
        val packageDocument = minimalDoctype + MiniatureEpub.validPackage()
        assertMalformed(directory, MiniatureEpub.validXhtml(), packageDocument = packageDocument)
        assertMalformed(
            directory,
            "<?xml version=\"1.0\"?>$minimalDoctype<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>&unresolved;</p></body></html>"
        )
    }

    @Test fun malformedFailuresReceiveOnlyFixedBoundaryStages() {
        val directory = Files.createTempDirectory("storyglass-malformed-stages").toFile()
        assertEquals(
            MalformedStage.CONTAINER,
            malformedStage(directory, MiniatureEpub.validXhtml(), container = "<!DOCTYPE html>" + MiniatureEpub.validContainer())
        )
        assertEquals(
            MalformedStage.PACKAGE,
            malformedStage(directory, MiniatureEpub.validXhtml(), packageDocument = "<!DOCTYPE html>" + MiniatureEpub.validPackage())
        )
        assertEquals(
            MalformedStage.XHTML,
            malformedStage(directory, "<html xmlns=\"urn:generated\"><body><p>Generated</p></body></html>")
        )
        assertEquals(
            MalformedStage.SPINE_REFERENCE,
            malformedStage(
                directory,
                MiniatureEpub.validXhtml(),
                packageDocument = MiniatureEpub.validPackage().replace("idref=\"chapter\"", "idref=\"missing\"")
            )
        )
    }

    private fun assertMalformed(
        directory: java.io.File,
        xhtml: String,
        container: String = MiniatureEpub.validContainer(),
        packageDocument: String = MiniatureEpub.validPackage()
    ) {
        val failure = runCatching {
            EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, xhtml, container = container, packageDocument = packageDocument)))
        }.exceptionOrNull() ?: fail("Expected malformed EPUB rejection")
        assertTrue("Expected ImportFailure.Malformed but was ${failure::class.java.simpleName}", failure is ImportFailure.Malformed)
    }

    private fun malformedStage(
        directory: java.io.File,
        xhtml: String,
        container: String = MiniatureEpub.validContainer(),
        packageDocument: String = MiniatureEpub.validPackage()
    ): MalformedStage {
        val failure = (runCatching {
            EpubParser().parse(StagedEpub(MiniatureEpub.create(directory, xhtml, container = container, packageDocument = packageDocument)))
        }.exceptionOrNull() as? ImportFailure.Malformed) ?: throw AssertionError("Expected staged malformed EPUB rejection")
        return failure.stage
    }

    private fun chapterEpub(directory: java.io.File, packageDocument: String, members: Map<String, String>): java.io.File {
        val file = directory.resolve("generated-chapters-${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { output ->
            val values = linkedMapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to MiniatureEpub.validContainer(),
                "OPS/package.opf" to packageDocument
            ) + members
            values.forEach { (name, value) ->
                output.putNextEntry(ZipEntry(name))
                output.write(value.toByteArray())
                output.closeEntry()
            }
        }
        return file
    }

    private fun xhtml(vararg blocks: String): String =
        """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body>${
            blocks.mapIndexed { index, value -> if (index == 0) "<h1>$value</h1>" else "<p>$value</p>" }.joinToString("")
        }</body></html>"""
}
