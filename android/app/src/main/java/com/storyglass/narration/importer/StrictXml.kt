package com.storyglass.narration.importer

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import org.jsoup.nodes.Entities
import java.io.ByteArrayInputStream

internal object StrictXml {
    private val MINIMAL_HTML_DOCTYPE = "<!DOCTYPE html>".toByteArray(Charsets.US_ASCII)
    private val XHTML_11_DOCTYPE = Regex(
        """<!DOCTYPE[ \t\r\n]+html[ \t\r\n]+PUBLIC[ \t\r\n]+"-//W3C//DTD XHTML 1.1//EN"[ \t\r\n]+"http://www\.w3\.org/TR/xhtml11/DTD/xhtml11\.dtd"[ \t\r\n]*>"""
    )
    private val NAMED_ENTITY = Regex("&([A-Za-z][A-Za-z0-9]*);")
    private val XML_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")

    fun parser(bytes: ByteArray): XmlPullParser {
        if (bytes.size > 2_000_000) throw ImportFailure.TooLarge()
        val prefix = bytes.copyOfRange(0, minOf(bytes.size, 2048)).toString(Charsets.UTF_8)
        if (prefix.contains("<!DOCTYPE", ignoreCase = true) || prefix.contains("<!ENTITY", ignoreCase = true)) throw ImportFailure.Malformed()
        return XmlPullParserFactory.newInstance().newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            runCatching { setFeature("http://xmlpull.org/v1/doc/features.html#process-docdecl", false) }
            setInput(ByteArrayInputStream(bytes), "UTF-8")
        }
    }

    /** Removes one exact approved XHTML prolog declaration without ever resolving it. */
    fun xhtmlParser(bytes: ByteArray): XmlPullParser = parser(sanitizeXhtmlProlog(bytes)).apply {
        // XHTML's standard characters are resolved from the bundled table,
        // never by fetching a DTD or honoring document-defined entities.
        NAMED_ENTITY.findAll(bytes.toString(Charsets.UTF_8)).map { it.groupValues[1] }.toSet().forEach { name ->
            if (name !in XML_ENTITIES && Entities.isNamedEntity(name))
                defineEntityReplacementText(name, Entities.getByName(name))
        }
    }

    /** Removes the standard NCX 2005 declaration without resolving its external DTD. */
    fun ncxParser(bytes: ByteArray): XmlPullParser = parser(sanitizeNcxProlog(bytes))

    private fun sanitizeXhtmlProlog(bytes: ByteArray): ByteArray {
        val sanitized = bytes.copyOf()
        var cursor = skipXmlWhitespace(bytes, if (startsWith(bytes, 0, UTF8_BOM)) UTF8_BOM.size else 0)
        if (startsWith(bytes, cursor, XML_DECLARATION_START)) {
            val end = indexOf(bytes, XML_DECLARATION_END, cursor + XML_DECLARATION_START.size)
            if (end < 0 || end + XML_DECLARATION_END.size > PROLOG_SCAN_LIMIT) return sanitized
            cursor = skipXmlWhitespace(bytes, end + XML_DECLARATION_END.size)
        }
        val prefix = bytes.copyOfRange(0, minOf(bytes.size, PROLOG_SCAN_LIMIT)).toString(Charsets.US_ASCII)
        val standard = XHTML_11_DOCTYPE.find(prefix, cursor)?.takeIf { it.range.first == cursor }
        val declarationLength = when {
            startsWith(bytes, cursor, MINIMAL_HTML_DOCTYPE) -> MINIMAL_HTML_DOCTYPE.size
            standard != null -> standard.value.length
            else -> return sanitized
        }
        sanitized.fill(' '.code.toByte(), cursor, cursor + declarationLength)
        return sanitized
    }

    private fun sanitizeNcxProlog(bytes: ByteArray): ByteArray {
        val sanitized = bytes.copyOf()
        val prefix = bytes.copyOfRange(0, minOf(bytes.size, PROLOG_SCAN_LIMIT)).toString(Charsets.US_ASCII)
        val match = NCX_2005_DOCTYPE.find(prefix) ?: return sanitized
        var cursor = skipXmlWhitespace(bytes, if (startsWith(bytes, 0, UTF8_BOM)) UTF8_BOM.size else 0)
        if (startsWith(bytes, cursor, XML_DECLARATION_START)) {
            val end = indexOf(bytes, XML_DECLARATION_END, cursor + XML_DECLARATION_START.size)
            if (end < 0) return sanitized
            cursor = skipXmlWhitespace(bytes, end + XML_DECLARATION_END.size)
        }
        if (match.range.first != cursor) return sanitized
        sanitized.fill(' '.code.toByte(), match.range.first, match.range.last + 1)
        return sanitized
    }

    private fun skipXmlWhitespace(bytes: ByteArray, start: Int): Int {
        var cursor = start
        while (cursor < bytes.size && cursor < PROLOG_SCAN_LIMIT &&
            bytes[cursor] in XML_WHITESPACE
        ) cursor++
        return cursor
    }

    private fun startsWith(bytes: ByteArray, offset: Int, expected: ByteArray): Boolean =
        offset >= 0 && offset + expected.size <= bytes.size && expected.indices.all { bytes[offset + it] == expected[it] }

    private fun indexOf(bytes: ByteArray, expected: ByteArray, start: Int): Int {
        val last = minOf(bytes.size - expected.size, PROLOG_SCAN_LIMIT - expected.size)
        for (offset in start..last) if (startsWith(bytes, offset, expected)) return offset
        return -1
    }

    fun XmlPullParser.requireNoDocDecl(event: Int) {
        if (event == XmlPullParser.DOCDECL || event == XmlPullParser.ENTITY_REF) throw ImportFailure.Malformed()
    }

    fun XmlPullParser.nextStrict(): Int = try {
        next()
    } catch (_: XmlPullParserException) {
        throw ImportFailure.Malformed()
    }

    private val XML_DECLARATION_START = "<?xml".toByteArray(Charsets.US_ASCII)
    private val UTF8_BOM = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())
    private val XML_DECLARATION_END = "?>".toByteArray(Charsets.US_ASCII)
    private val XML_WHITESPACE = byteArrayOf(0x20, 0x09, 0x0a, 0x0d)
    private val NCX_2005_DOCTYPE = Regex(
        """<!DOCTYPE\s+ncx\s+PUBLIC\s+["']-//NISO//DTD ncx 2005-1//EN["']\s+["']http://www\.daisy\.org/z3986/2005/ncx-2005-1\.dtd["']\s*>"""
    )
    private const val PROLOG_SCAN_LIMIT = 2048
}
