package com.storyglass.narration.importer

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale

class CommonBookParsers {
    fun parseText(staged: StagedBook): ParsedEdition {
        val text = decodeText(sourceBytes(staged))
        return CanonicalEditionBuilder.build(
            staged,
            null,
            ImportProfiles.TXT_TEXT_V1,
            plainTextParagraphs(text)
        )
    }

    fun parseMarkdown(staged: StagedBook): ParsedEdition {
        val lines = decodeText(sourceBytes(staged)).replace("\r\n", "\n").replace('\r', '\n').lines()
        val paragraphs = mutableListOf<ImportedParagraph>()
        val current = StringBuilder()
        var title: String? = null
        var fenced = false

        fun flush() {
            cleanMarkdown(current.toString()).takeIf(String::isNotBlank)?.let { paragraphs += ImportedParagraph(it) }
            current.clear()
        }

        var index = 0
        while (index < lines.size) {
            val raw = lines[index]
            val line = raw.trim()
            if (line.startsWith("```") || line.startsWith("~~~")) {
                flush()
                fenced = !fenced
                index++
                continue
            }
            if (!fenced) {
                val heading = MARKDOWN_HEADING.matchEntire(line)
                if (heading != null) {
                    flush()
                    val label = cleanMarkdown(heading.groupValues[2].trim().trimEnd('#').trim())
                    if (heading.groupValues[1].length == 1 && title == null) title = label
                    if (label.isNotBlank()) paragraphs += ImportedParagraph(label, label)
                    index++
                    continue
                }
                if (index + 1 < lines.size && line.isNotBlank() && SETEXT_HEADING.matches(lines[index + 1].trim())) {
                    flush()
                    val label = cleanMarkdown(line)
                    if (lines[index + 1].trim().startsWith('=') && title == null) title = label
                    if (label.isNotBlank()) paragraphs += ImportedParagraph(label, label)
                    index += 2
                    continue
                }
            }
            when {
                line.isBlank() -> flush()
                raw.firstOrNull()?.isWhitespace() == true && fenced -> current.append(raw.trim()).append('\n')
                else -> current.append(if (current.isEmpty()) "" else " ").append(line)
            }
            index++
        }
        flush()
        return CanonicalEditionBuilder.build(staged, title, ImportProfiles.MARKDOWN_TEXT_V1, paragraphs)
    }

    fun parseHtml(staged: StagedBook): ParsedEdition {
        val bytes = sourceBytes(staged)
        rejectXmlDeclarations(bytes)
        val document = parseJsoup(bytes, Parser.htmlParser())
        val author = document.select("meta").filter { meta ->
            val name = meta.attr("name").ifBlank { meta.attr("property") }
            name.equals("author", true) || name.equals("dc.creator", true)
        }.mapNotNull { it.attr("content").takeIf(String::isNotBlank) }
            .joinToString(", ").takeIf(String::isNotBlank)
        document.select("script,style,noscript,template,svg,math,canvas,[hidden]").remove()
        return buildDecodedHtml(staged, document.title(), ImportProfiles.HTML_TEXT_V1, listOf(document), author)
    }

    internal fun buildDecodedHtml(
        staged: StagedBook,
        title: String?,
        profile: String,
        documents: List<Document>,
        author: String? = null
    ): ParsedEdition {
        val paragraphs = documents.flatMap(::htmlParagraphs)
        return CanonicalEditionBuilder.build(staged, title, profile, paragraphs, author)
    }

    fun parseFb2(staged: StagedBook): ParsedEdition {
        val bytes = if (isZip(staged.file)) {
            malformedAt(MalformedStage.ARCHIVE_ENTRY) {
                SecureArchive(staged.file, 128, MAX_XML_BYTES.toLong(), MAX_ARCHIVE_BYTES).use { archive ->
                    val candidates = archive.names.filter { it.endsWith(".fb2", ignoreCase = true) }
                    if (candidates.size != 1) throw ImportFailure.Malformed(MalformedStage.FORMAT)
                    archive.bytes(candidates.single())
                }
            }
        } else sourceBytes(staged)
        val document = parseXml(bytes)
        val title = document.getAllElements().firstOrNull { it.localTag() == "book-title" }?.text()
        val authors = document.getAllElements().filter { it.localTag() == "author" }
            .mapNotNull { authorElement ->
                listOf("first-name", "middle-name", "last-name", "nickname")
                    .mapNotNull { name -> authorElement.children().firstOrNull { it.localTag() == name }?.text()?.trim() }
                    .joinToString(" ").takeIf(String::isNotBlank)
            }
        val author = authors.joinToString(", ").takeIf(String::isNotBlank)
        val body = document.getAllElements().firstOrNull {
            it.localTag() == "body" && it.attrByLocalName("name").lowercase(Locale.ROOT) !in FB2_SECONDARY_BODIES
        } ?: throw ImportFailure.Malformed(MalformedStage.TEXT)

        val paragraphs = body.getAllElements().mapNotNull { element ->
            val tag = element.localTag()
            if (tag !in FB2_TEXT_BLOCKS || element.hasAncestorLocal("binary")) return@mapNotNull null
            val text = element.text()
            val inTitle = tag == "p" && element.parents().any { it.localTag() == "title" }
            val chapter = if (inTitle || tag == "subtitle") text else null
            ImportedParagraph(text, chapter)
        }
        return CanonicalEditionBuilder.build(staged, title, ImportProfiles.FB2_TEXT_V1, paragraphs, author)
    }

    fun parseRtf(staged: StagedBook): ParsedEdition {
        val decoded = RtfTextDecoder.decode(sourceBytes(staged))
        return CanonicalEditionBuilder.build(
            staged,
            decoded.title,
            ImportProfiles.RTF_TEXT_V1,
            decoded.paragraphs.map { text -> ImportedParagraph(text, chapterLabel(text)) }
        )
    }

    fun parseDocx(staged: StagedBook): ParsedEdition = malformedAt(MalformedStage.OFFICE) {
        SecureArchive(staged.file, 2_048, MAX_XML_BYTES.toLong(), MAX_ARCHIVE_BYTES).use { archive ->
            if (archive.names.any { it.equals("EncryptedPackage", true) || it.equals("EncryptionInfo", true) }) {
                throw ImportFailure.DrmProtected()
            }
            val document = parseXml(archive.bytes("word/document.xml"))
            val core = archive.names.firstOrNull { it.equals("docProps/core.xml", true) }
                ?.let(archive::bytes)?.let(::parseXml)
            val title = core?.getAllElements()?.firstOrNull { it.localTag() == "title" }?.text()
            val author = core?.getAllElements()?.firstOrNull { it.localTag() == "creator" }?.text()
            val paragraphs = document.getAllElements().filter { it.localTag() == "p" }.mapNotNull { paragraph ->
                val text = officeText(paragraph)
                if (text.isBlank()) return@mapNotNull null
                val style = paragraph.getAllElements().firstOrNull { it.localTag() == "pstyle" }
                    ?.attrByLocalName("val").orEmpty()
                val outline = paragraph.getAllElements().firstOrNull { it.localTag() == "outlinelvl" }
                    ?.attrByLocalName("val")?.toIntOrNull()
                val heading = style.startsWith("heading", ignoreCase = true) || outline != null
                ImportedParagraph(text, text.takeIf { heading })
            }
            CanonicalEditionBuilder.build(staged, title, ImportProfiles.DOCX_TEXT_V1, paragraphs, author)
        }
    }

    fun parseOdt(staged: StagedBook): ParsedEdition = malformedAt(MalformedStage.OFFICE) {
        SecureArchive(staged.file, 2_048, MAX_XML_BYTES.toLong(), MAX_ARCHIVE_BYTES).use { archive ->
            archive.names.firstOrNull { it.equals("META-INF/manifest.xml", true) }?.let { path ->
                val manifest = archive.bytes(path)
                if (manifest.toString(Charsets.UTF_8).contains("encryption-data", ignoreCase = true)) {
                    throw ImportFailure.DrmProtected()
                }
            }
            val document = parseXml(archive.bytes("content.xml"))
            val meta = archive.names.firstOrNull { it.equals("meta.xml", true) }
                ?.let(archive::bytes)?.let(::parseXml)
            val title = meta?.getAllElements()?.firstOrNull { it.localTag() == "title" }?.text()
            val author = meta?.getAllElements()?.firstOrNull {
                it.localTag() == "initial-creator" || it.localTag() == "creator"
            }?.text()
            val paragraphs = document.getAllElements().mapNotNull { element ->
                val tag = element.localTag()
                if (tag !in setOf("p", "h") || element.hasAncestorLocal(*ODT_IGNORED_ANCESTORS)) return@mapNotNull null
                val text = officeText(element)
                if (text.isBlank()) null else ImportedParagraph(text, text.takeIf { tag == "h" })
            }
            CanonicalEditionBuilder.build(staged, title, ImportProfiles.ODT_TEXT_V1, paragraphs, author)
        }
    }

    private fun sourceBytes(staged: StagedBook): ByteArray {
        val size = staged.file.length()
        if (size < 0 || size > MAX_SOURCE_BYTES) throw ImportFailure.TooLarge()
        return staged.file.readBytes()
    }

    private fun plainTextParagraphs(value: String): List<ImportedParagraph> {
        val normalized = value.replace("\r\n", "\n").replace('\r', '\n')
        return normalized.split(Regex("(?:\\n[ \\t]*\\n)+|\\f+"))
            .map { block -> block.lines().joinToString(" ") { it.trim() }.trim() }
            .filter(String::isNotBlank)
            .map { text -> ImportedParagraph(text, chapterLabel(text)) }
    }

    private fun chapterLabel(text: String): String? {
        val normalized = CanonicalEditionBuilder.normalize(text)
        return normalized.takeIf {
            it.length in 1..120 && (CHAPTER_HEADING.matches(it) ||
                it.length <= 60 && it.any(Char::isLetter) && it == it.uppercase(Locale.ROOT))
        }
    }

    private fun htmlParagraphs(document: Document): List<ImportedParagraph> {
        val containersWithSelectedDescendants = Collections.newSetFromMap(
            IdentityHashMap<Element, Boolean>()
        )
        fun markSelectedDescendants(element: Element): Boolean {
            var hasSelectedDescendant = false
            element.children().forEach { child ->
                if (markSelectedDescendants(child)) hasSelectedDescendant = true
            }
            val tag = element.localTag()
            if (tag in HTML_CONTAINER_BLOCKS && hasSelectedDescendant) {
                containersWithSelectedDescendants.add(element)
            }
            return tag in HTML_SELECTED_BLOCKS || hasSelectedDescendant
        }
        markSelectedDescendants(document)
        val selected = document.getAllElements().filter { it.localTag() in HTML_SELECTED_BLOCKS }
        val result = mutableListOf<ImportedParagraph>()
        selected.forEach { element ->
            if (element in containersWithSelectedDescendants) return@forEach
            val text = element.text()
            if (text.isBlank()) return@forEach
            val chapter = text.takeIf { element.localTag() in HTML_HEADINGS }
            if (result.lastOrNull()?.text != text) result += ImportedParagraph(text, chapter)
        }
        if (result.isEmpty()) document.body()?.text()?.takeIf(String::isNotBlank)?.let { result += ImportedParagraph(it) }
        return result
    }

    private fun parseXml(bytes: ByteArray): Document {
        rejectXmlDeclarations(bytes)
        return parseJsoup(bytes, Parser.xmlParser())
    }

    private fun parseJsoup(bytes: ByteArray, parser: Parser): Document {
        if (bytes.size > MAX_XML_BYTES) throw ImportFailure.TooLarge()
        return try {
            parser.setMaxDepth(MAX_XML_DEPTH)
            Jsoup.parse(ByteArrayInputStream(bytes), null, "", parser)
        } catch (failure: ImportFailure) {
            throw failure
        } catch (_: Throwable) {
            throw ImportFailure.Malformed(MalformedStage.TEXT)
        }
    }

    private fun rejectXmlDeclarations(bytes: ByteArray) {
        val prefix = bytes.copyOfRange(0, minOf(bytes.size, XML_DECLARATION_SCAN_BYTES))
        val decoded = when {
            prefix.size >= 2 && prefix[0] == 0xff.toByte() && prefix[1] == 0xfe.toByte() ->
                prefix.copyOfRange(2, prefix.size).toString(Charsets.UTF_16LE)
            prefix.size >= 2 && prefix[0] == 0xfe.toByte() && prefix[1] == 0xff.toByte() ->
                prefix.copyOfRange(2, prefix.size).toString(Charsets.UTF_16BE)
            else -> prefix.toString(Charsets.UTF_8)
        }
        if (decoded.contains("<!ENTITY", true)) throw ImportFailure.Malformed(MalformedStage.TEXT)
        val doctype = Regex("<!DOCTYPE\\s+([^>\\[]+)(?:\\[[\\s\\S]*)?", RegexOption.IGNORE_CASE).find(decoded)
        if (doctype != null && !doctype.value.matches(Regex("<!DOCTYPE\\s+html\\s*", RegexOption.IGNORE_CASE))) {
            throw ImportFailure.Malformed(MalformedStage.TEXT)
        }
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size > MAX_SOURCE_BYTES) throw ImportFailure.TooLarge()
        return when {
            bytes.startsWithBytes(UTF8_BOM) -> strictDecode(bytes, UTF8_BOM.size, Charsets.UTF_8)
            bytes.startsWithBytes(UTF16LE_BOM) -> strictDecode(bytes, UTF16LE_BOM.size, Charsets.UTF_16LE)
            bytes.startsWithBytes(UTF16BE_BOM) -> strictDecode(bytes, UTF16BE_BOM.size, Charsets.UTF_16BE)
            else -> runCatching { strictDecode(bytes, 0, Charsets.UTF_8) }
                .getOrElse { strictDecode(bytes, 0, Charset.forName("windows-1252")) }
        }.replace("\u0000", "")
    }

    private fun strictDecode(bytes: ByteArray, offset: Int, charset: Charset): String = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
        .toString()

    private fun cleanMarkdown(value: String): String = value
        .replace(Regex("!\\[([^]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
        .replace(Regex("^\\s{0,3}(?:[-+*]|\\d+[.)])\\s+"), "")
        .replace(Regex("[*_~`]"), "")
        .trim()

    private fun officeText(element: Element): String {
        val output = StringBuilder()
        fun append(node: Node) {
            when (node) {
                is TextNode -> output.append(node.wholeText)
                is Element -> when (node.localTag()) {
                    "tab" -> output.append(' ')
                    "br", "line-break" -> output.append(' ')
                    "s" -> output.append(" ".repeat(node.attrByLocalName("c").toIntOrNull()?.coerceIn(1, 100) ?: 1))
                    "del", "instrtext", "annotation", "tracked-changes" -> Unit
                    else -> node.childNodes().forEach(::append)
                }
                else -> node.childNodes().forEach(::append)
            }
        }
        append(element)
        return output.toString()
    }

    private fun Element.localTag(): String = tagName().substringAfter(':').lowercase(Locale.ROOT)

    private fun Element.attrByLocalName(name: String): String = attributes().asList()
        .firstOrNull { it.key.substringAfter(':').equals(name, ignoreCase = true) }?.value.orEmpty()

    private fun Element.hasAncestorLocal(vararg names: String): Boolean {
        val expected = names.toSet()
        return parents().any { it.localTag() in expected }
    }

    private fun isZip(file: java.io.File): Boolean = file.inputStream().use { input ->
        input.readAtMost(4).contentEquals(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4))
    }

    private fun ByteArray.startsWithBytes(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    companion object {
        private const val MAX_SOURCE_BYTES = 64 * 1024 * 1024
        private const val MAX_XML_BYTES = 32 * 1024 * 1024
        private const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
        private const val MAX_XML_DEPTH = 256
        private const val XML_DECLARATION_SCAN_BYTES = 8 * 1024
        private val UTF8_BOM = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())
        private val UTF16LE_BOM = byteArrayOf(0xff.toByte(), 0xfe.toByte())
        private val UTF16BE_BOM = byteArrayOf(0xfe.toByte(), 0xff.toByte())
        private val MARKDOWN_HEADING = Regex("^(#{1,6})\\s+(.+?)\\s*$")
        private val SETEXT_HEADING = Regex("^(?:=+|-+)$")
        private val CHAPTER_HEADING = Regex(
            "(?i)^(?:chapter|book|part|section|prologue|epilogue|introduction|preface|afterword|appendix)(?:\\s+.+)?$"
        )
        private val FB2_SECONDARY_BODIES = setOf("notes", "comments", "footnotes")
        private val FB2_TEXT_BLOCKS = setOf("p", "v", "subtitle", "text-author", "td", "th")
        private const val HTML_BLOCK_SELECTOR =
            "h1,h2,h3,h4,h5,h6,p,li,blockquote,pre,dt,dd,figcaption,td,th,div"
        private val HTML_HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
        private val HTML_CONTAINER_BLOCKS = setOf("div", "li", "blockquote")
        private val HTML_SELECTED_BLOCKS = HTML_HEADINGS + setOf(
            "p", "li", "blockquote", "pre", "dt", "dd", "figcaption", "td", "th", "div"
        )
        private val ODT_IGNORED_ANCESTORS = arrayOf("annotation", "tracked-changes", "deletion")
    }
}
