package com.storyglass.narration.importer

import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.Normalizer

class EpubParser {
    fun parse(staged: StagedEpub, captureItalics: Boolean = false): ParsedEdition {
        val sourceHash = Digests.sha256(staged.file)
        malformedAt(MalformedStage.ARCHIVE_ENTRY) {
            SecureArchive(staged.file, 512, 8L * 1024 * 1024, 48L * 1024 * 1024)
        }.use { archive ->
            if (archive.names.any { it.equals("META-INF/encryption.xml", ignoreCase = true) }) throw ImportFailure.Unsupported()
            val mimetype = archive.bytes("mimetype").toString(Charsets.US_ASCII)
            if (mimetype != "application/epub+zip") throw ImportFailure.Unsupported()
            val opfPath = malformedAt(MalformedStage.CONTAINER) {
                containerPath(archive.bytes("META-INF/container.xml"))
            }
            val packageData = malformedAt(MalformedStage.PACKAGE) {
                packageData(archive.bytes(opfPath), opfPath)
            }
            val stylesByParagraph = mutableListOf<List<CanonicalItalicSpan>>()
            val documents = packageData.spine.map { itemId ->
                val item = packageData.manifest[itemId] ?: throw ImportFailure.Malformed(MalformedStage.SPINE_REFERENCE)
                if (item.mediaType !in XHTML_TYPES) throw ImportFailure.Unsupported()
                item.path to malformedAt(MalformedStage.XHTML) {
                    val bytes = archive.bytes(item.path)
                    if (captureItalics) xhtmlParagraphs(bytes, italicOutput = stylesByParagraph,
                        italicStyles = EpubItalicStyles.forDocument(bytes) { href ->
                            runCatching { archive.bytes(SecureArchive.resolve(item.path, href)) }.getOrNull()
                        })
                    else xhtmlParagraphs(bytes)
                }
            }
            val paragraphs = documents.flatMap { it.second }
            if (paragraphs.isEmpty()) throw ImportFailure.Unsupported()
            val canonicalText = paragraphs.joinToString("\n\n")
            if (canonicalText.length > MAX_CANONICAL_UTF16) throw ImportFailure.TooLarge()
            val italicSpans = if (captureItalics) {
                check(paragraphs.size == stylesByParagraph.size)
                val result = mutableListOf<CanonicalItalicSpan>()
                var start = 0
                paragraphs.forEachIndexed { index, paragraph ->
                    stylesByParagraph[index].forEach { local ->
                        if (result.size < MAX_VISUAL_ITALIC_RANGES) result +=
                            CanonicalItalicSpan(start + local.start, start + local.endExclusive)
                    }
                    start += paragraph.length + 2
                }
                result.toList()
            } else emptyList()
            val canonicalHash = Digests.sha256(canonicalText.toByteArray(Charsets.UTF_8))
            val identityMaterial = listOf(sourceHash, canonicalHash, ImportProfiles.EPUB_TEXT_V1,
                canonicalText.length.toString(), paragraphs.size.toString()).joinToString("\n")
            val editionId = Digests.sha256(identityMaterial.toByteArray(Charsets.UTF_8))
            val documentStarts = linkedMapOf<String, Int>()
            var cursor = 0
            documents.forEach { (path, values) ->
                if (values.isNotEmpty()) {
                    if (cursor > 0) cursor += 2
                    documentStarts[path] = cursor
                    values.forEachIndexed { index, value ->
                        cursor += value.length
                        if (index != values.lastIndex) cursor += 2
                    }
                }
            }
            val chapterIndex = ChapterIndex(malformedAt(MalformedStage.PACKAGE) {
                chapterEntries(archive, packageData, documentStarts)
            })
            val pageIndex = EstimatedPageIndex.from(canonicalText)
            return ParsedEdition(
                EditionIdentity(editionId, sourceHash, canonicalHash, ImportProfiles.EPUB_TEXT_V1, canonicalText.length, paragraphs.size),
                packageData.title.take(200).ifBlank { "Imported EPUB" }, packageData.author,
                canonicalText, chapterIndex, pageIndex, staged,
                readingStart(archive, packageData, opfPath, documentStarts), italicSpans
            )
        }
    }

    private fun containerPath(bytes: ByteArray): String {
        val parser = StrictXml.parser(bytes)
        var path: String? = null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            if (parser.eventType == XmlPullParser.START_TAG && parser.namespace == CONTAINER_NS && parser.name == "rootfile") {
                if (path != null) throw ImportFailure.Malformed(MalformedStage.CONTAINER)
                path = parser.getAttributeValue(null, "full-path")
            }
            StrictXml.run { parser.nextStrict() }
        }
        return SecureArchive.normalizePath(path ?: throw ImportFailure.Malformed(MalformedStage.CONTAINER))
    }

    private data class ManifestItem(val path: String, val mediaType: String, val properties: Set<String>)
    private data class PackageData(
        val title: String,
        val author: String?,
        val manifest: Map<String, ManifestItem>,
        val spine: List<String>,
        val ncxId: String?,
        val guide: List<Pair<String, String>>
    )

    private fun packageData(bytes: ByteArray, opfPath: String): PackageData {
        val parser = StrictXml.parser(bytes)
        val manifest = linkedMapOf<String, ManifestItem>()
        val spine = mutableListOf<String>()
        var title = ""
        val authors = mutableListOf<String>()
        var ncxId: String? = null
        val guide = mutableListOf<Pair<String, String>>()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            if (parser.eventType == XmlPullParser.START_TAG) {
                when {
                    parser.namespace == OPF_NS && parser.name == "package" -> {
                        val version = parser.getAttributeValue(null, "version") ?: throw ImportFailure.Malformed(MalformedStage.PACKAGE)
                        if (!(version.startsWith("2.") || version.startsWith("3."))) throw ImportFailure.Unsupported()
                    }
                    parser.namespace == OPF_NS && parser.name == "item" -> {
                        val id = parser.getAttributeValue(null, "id") ?: throw ImportFailure.Malformed(MalformedStage.PACKAGE)
                        val href = parser.getAttributeValue(null, "href") ?: throw ImportFailure.Malformed(MalformedStage.PACKAGE)
                        val media = parser.getAttributeValue(null, "media-type") ?: throw ImportFailure.Malformed(MalformedStage.PACKAGE)
                        val properties = parser.getAttributeValue(null, "properties").orEmpty()
                            .split(Regex("\\s+")).filter(String::isNotBlank).toSet()
                        if (manifest.put(id, ManifestItem(SecureArchive.resolve(opfPath, href), media, properties)) != null) throw ImportFailure.Malformed(MalformedStage.PACKAGE)
                    }
                    parser.namespace == OPF_NS && parser.name == "spine" -> ncxId = parser.getAttributeValue(null, "toc")
                    parser.namespace == OPF_NS && parser.name == "itemref" -> spine += parser.getAttributeValue(null, "idref") ?: throw ImportFailure.Malformed(MalformedStage.SPINE_REFERENCE)
                    parser.namespace == OPF_NS && parser.name == "reference" -> {
                        val type = parser.getAttributeValue(null, "type").orEmpty()
                        parser.getAttributeValue(null, "href")?.let { guide += type to it }
                    }
                    parser.namespace == DC_NS && parser.name == "title" -> title = parser.nextText()
                    parser.namespace == DC_NS && parser.name == "creator" -> parser.nextText().let(authors::add)
                }
            }
            StrictXml.run { parser.nextStrict() }
        }
        if (manifest.isEmpty() || spine.isEmpty()) throw ImportFailure.Unsupported()
        return PackageData(
            normalizeText(title),
            CanonicalEditionBuilder.normalizeMetadata(
                authors.mapNotNull(CanonicalEditionBuilder::normalizeMetadata)
                    .map { com.storyglass.narration.core.AuthorNames.parse(it).displayName }.joinToString("; ")
            ),
            manifest, spine, ncxId, guide
        )
    }

    /** Honor explicit narrative landmarks only; never infer a start from TOC order or chapter labels. */
    private fun readingStart(archive: SecureArchive, data: PackageData, opfPath: String,
        starts: Map<String, Int>): Int? = runCatching {
        val hints = mutableListOf<Pair<String, String>>()
        data.manifest.values.firstOrNull { "nav" in it.properties }?.let { nav ->
            val parser = StrictXml.xhtmlParser(archive.bytes(nav.path))
            var landmarkDepth: Int? = null
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
                if (parser.eventType == XmlPullParser.START_TAG) {
                    val types = parser.getAttributeValue(EPUB_NS, "type").orEmpty().split(Regex("\\s+"))
                    if (parser.name == "nav" && "landmarks" in types) landmarkDepth = parser.depth
                    if (landmarkDepth != null && parser.name == "a" && "bodymatter" in types)
                        parser.getAttributeValue(null, "href")?.let { hints += nav.path to it }
                }
                if (parser.eventType == XmlPullParser.END_TAG && parser.depth == landmarkDepth) landmarkDepth = null
                StrictXml.run { parser.nextStrict() }
            }
        }
        data.guide.filter { it.first == "text" }.forEach { hints += opfPath to it.second }
        hints.firstNotNullOfOrNull { (base, href) ->
            val path = SecureArchive.resolve(base, href.substringBefore('#'))
            val documentStart = starts[path] ?: return@firstNotNullOfOrNull null
            // Broken guides frequently label the cover/title page as text. Never honor those.
            val rejectedGuide = data.guide.any { (type, target) -> type in FRONT_MATTER_TYPES &&
                SecureArchive.resolve(opfPath, target.substringBefore('#')) == path }
            if (rejectedGuide) return@firstNotNullOfOrNull null
            val bytes = archive.bytes(path)
            val structure = StrictXml.xhtmlParser(bytes)
            var rejected = false
            while (structure.eventType != XmlPullParser.END_DOCUMENT) {
                if (structure.eventType == XmlPullParser.START_TAG && structure.name in setOf("body", "section", "nav")) {
                    val types = structure.getAttributeValue(EPUB_NS, "type").orEmpty().split(Regex("\\s+"))
                    if (types.any { it in FRONT_MATTER_TYPES }) rejected = true
                }
                StrictXml.run { structure.nextStrict() }
            }
            val anchors = mutableMapOf<String, Int>()
            val values = xhtmlParagraphs(bytes, anchors)
            if (rejected || values.isEmpty() || values.all { it.equals(data.title, true) ||
                    it.lowercase(java.util.Locale.ROOT) in FRONT_MATTER_LABELS }) return@firstNotNullOfOrNull null
            val fragment = href.substringAfter('#', "")
            val paragraph = if (fragment.isEmpty()) 0 else anchors[fragment] ?: return@firstNotNullOfOrNull null
            documentStart + values.take(paragraph).sumOf { it.length + 2 }
        }
    }.getOrNull()

    private fun chapterEntries(
        archive: SecureArchive,
        packageData: PackageData,
        documentStarts: Map<String, Int>
    ): List<EditionChapter> {
        val (entries, navigationPath) = packageData.manifest.values.firstOrNull { "nav" in it.properties }?.let { nav ->
            navigationEntries(archive.bytes(nav.path)) to nav.path
        } ?: packageData.ncxId?.let(packageData.manifest::get)?.let { ncx ->
            ncxEntries(archive.bytes(ncx.path)) to ncx.path
        } ?: (emptyList<Pair<String, String>>() to "")
        return entries.mapNotNull { (href, label) ->
            val localPath = href.substringBefore('#').takeIf(String::isNotBlank) ?: return@mapNotNull null
            val resolved = SecureArchive.resolve(navigationPath, localPath)
            val start = documentStarts[resolved] ?: return@mapNotNull null
            normalizeText(label).take(200).takeIf {
                it.isNotBlank() && !it.equals(packageData.title, ignoreCase = true) &&
                    it.lowercase(java.util.Locale.ROOT) !in FRONT_MATTER_LABELS
            }?.let { EditionChapter(start, it) }
        }.distinctBy(EditionChapter::canonicalStart).sortedBy(EditionChapter::canonicalStart)
    }

    private fun navigationEntries(bytes: ByteArray): List<Pair<String, String>> {
        val parser = StrictXml.xhtmlParser(bytes)
        val entries = mutableListOf<Pair<String, String>>()
        var href: String? = null
        var depth = 0
        val label = StringBuilder()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            when (parser.eventType) {
                XmlPullParser.START_TAG -> if (parser.namespace == XHTML_NS && parser.name == "a" && href == null) {
                    href = parser.getAttributeValue(null, "href")
                    depth = 1
                    label.clear()
                } else if (href != null) depth++
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (href != null) label.append(parser.text).append(' ')
                XmlPullParser.END_TAG -> if (href != null && --depth == 0) {
                    entries += requireNotNull(href) to label.toString()
                    href = null
                }
            }
            StrictXml.run { parser.nextStrict() }
        }
        return entries
    }

    private fun ncxEntries(bytes: ByteArray): List<Pair<String, String>> {
        val parser = StrictXml.ncxParser(bytes)
        val entries = mutableListOf<Pair<String, String>>()
        var label = ""
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            if (parser.eventType == XmlPullParser.START_TAG) {
                if (parser.name == "text") label = parser.nextText()
                if (parser.name == "content") parser.getAttributeValue(null, "src")?.let { entries += it to label }
            }
            StrictXml.run { parser.nextStrict() }
        }
        return entries
    }

    private fun xhtmlParagraphs(
        bytes: ByteArray,
        anchors: MutableMap<String, Int>? = null,
        italicOutput: MutableList<List<CanonicalItalicSpan>>? = null,
        italicStyles: EpubItalicStyles? = null
    ): List<String> {
        val parser = StrictXml.xhtmlParser(bytes)
        val paragraphs = mutableListOf<String>()
        var captureDepth = 0
        var ignoredDepth = 0
        var svgDepth = 0
        val current = StringBuilder()
        val pendingAnchors = mutableListOf<String>()
        val styleStack = mutableListOf<Boolean>()
        val styledRuns = mutableListOf<IntRange>()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            StrictXml.run { parser.requireNoDocDecl(parser.eventType) }
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (italicOutput != null) styleStack += (italicStyles?.elementItalic(parser)
                        ?: (styleStack.lastOrNull() == true))
                    for (i in 0 until parser.attributeCount) {
                        if (parser.getAttributeName(i) in RESOURCE_ATTRIBUTES) {
                            val value = parser.getAttributeValue(i)
                            val inertAnchorHref = parser.namespace == XHTML_NS && parser.name == "a" &&
                                parser.getAttributeName(i) == "href" && parser.getAttributeNamespace(i).isNullOrEmpty()
                            if (value.startsWith("//") ||
                                value.contains(Regex("^[A-Za-z][A-Za-z0-9+.-]*:")) && !inertAnchorHref
                            ) throw ImportFailure.Unsupported()
                        }
                    }
                    when {
                        svgDepth > 0 -> {
                            if (parser.namespace != SVG_NS) throw ImportFailure.Malformed(MalformedStage.XHTML)
                            svgDepth++
                        }
                        parser.namespace == SVG_NS && parser.name == "svg" -> svgDepth = 1
                        parser.namespace != XHTML_NS -> throw ImportFailure.Malformed(MalformedStage.XHTML)
                        else -> {
                            if (parser.name in IGNORED) ignoredDepth++
                            if (ignoredDepth == 0 && captureDepth == 0 && parser.name !in setOf("html", "head", "title"))
                                parser.getAttributeValue(null, "id")?.let(pendingAnchors::add)
                            if (ignoredDepth == 0 && parser.name in BLOCKS) {
                                if (captureDepth == 0) {
                                    current.clear()
                                    styledRuns.clear()
                                }
                                captureDepth++
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (captureDepth > 0 && ignoredDepth == 0 && svgDepth == 0) {
                    val start = current.length
                    current.append(parser.text).append(' ')
                    if (styleStack.lastOrNull() == true && styledRuns.size < MAX_VISUAL_ITALIC_RANGES) {
                        val previous = styledRuns.lastOrNull()
                        if (previous != null && previous.last + 1 == start)
                            styledRuns[styledRuns.lastIndex] = previous.first until current.length
                        else styledRuns += start until current.length
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (styleStack.isNotEmpty()) styleStack.removeAt(styleStack.lastIndex)
                    if (svgDepth > 0) {
                        if (parser.namespace != SVG_NS) throw ImportFailure.Malformed(MalformedStage.XHTML)
                        svgDepth--
                    } else {
                        if (parser.name in IGNORED && ignoredDepth > 0) ignoredDepth--
                        if (ignoredDepth == 0 && parser.name in BLOCKS && captureDepth > 0) {
                            captureDepth--
                            if (captureDepth == 0) normalizeText(current.toString()).takeIf(String::isNotBlank)?.let {
                                pendingAnchors.forEach { id -> anchors?.putIfAbsent(id, paragraphs.size) }
                                pendingAnchors.clear()
                                paragraphs.add(it)
                                italicOutput?.add(styledRuns.mapNotNull { run ->
                                    val prefix = normalizeText(current.substring(0, run.first)).length
                                    val expected = normalizeText(current.substring(run.first, run.last + 1))
                                    val start = (prefix..minOf(prefix + 1, it.length)).firstOrNull { at ->
                                        expected.isNotEmpty() && it.startsWith(expected, at)
                                    }
                                    start?.let { at -> CanonicalItalicSpan(at, at + expected.length) }
                                })
                            }
                        }
                    }
                }
            }
            StrictXml.run { parser.nextStrict() }
        }
        return paragraphs
    }

    private fun normalizeText(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
        .replace(WHITESPACE, " ").trim()

    companion object {
        private const val CONTAINER_NS = "urn:oasis:names:tc:opendocument:xmlns:container"
        private const val OPF_NS = "http://www.idpf.org/2007/opf"
        private const val DC_NS = "http://purl.org/dc/elements/1.1/"
        private const val XHTML_NS = "http://www.w3.org/1999/xhtml"
        private const val SVG_NS = "http://www.w3.org/2000/svg"
        private const val EPUB_NS = "http://www.idpf.org/2007/ops"
        private const val MAX_CANONICAL_UTF16 = 8_000_000
        private const val MAX_VISUAL_ITALIC_RANGES = 50_000
        private val XHTML_TYPES = setOf("application/xhtml+xml")
        private val BLOCKS = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "pre")
        private val IGNORED = setOf("script", "style", "svg", "math")
        private val RESOURCE_ATTRIBUTES = setOf("src", "href", "poster", "data")
        private val FRONT_MATTER_LABELS = setOf("contents", "table of contents", "title page", "cover")
        private val FRONT_MATTER_TYPES = setOf("cover", "title-page", "titlepage", "toc", "frontmatter",
            "copyright-page", "copyright", "dedication", "acknowledgments", "index")
        private val WHITESPACE = Regex("[\\p{Z}\\s]+")
    }
}
