package com.storyglass.narration.importer

import org.xmlpull.v1.XmlPullParser

/** Bounded, inert subset of EPUB styling. Never loads URLs or changes canonical text. */
internal class EpubItalicStyles private constructor(private val rules: List<Rule>) {
    private data class Rule(val tag: String?, val klass: String?, val italic: Boolean, val rank: Int)

    fun elementItalic(parser: XmlPullParser): Boolean? {
        val tag = parser.name.lowercase()
        val classes = parser.getAttributeValue(null, "class").orEmpty().split(WHITESPACE).toSet()
        val inline = declaration(parser.getAttributeValue(null, "style").orEmpty())
        if (inline != null) return inline
        val rule = rules.asReversed().filter { (it.tag == null || it.tag == tag) &&
            (it.klass == null || it.klass in classes) }.maxByOrNull(Rule::rank)
        return rule?.italic ?: true.takeIf { tag == "em" || tag == "i" }
    }

    companion object {
        private const val MAX_CSS_CHARS = 384_000
        private const val MAX_SHEETS = 16
        private const val MAX_RULES = 4_096
        private val WHITESPACE = Regex("\\s+")
        private val CSS_COMMENT = Regex("/\\*[\\s\\S]*?\\*/")
        private val CSS_BLOCK = Regex("([^{}]+)\\{([^{}]+)\\}")
        private val SELECTOR = Regex("(?:([a-zA-Z][a-zA-Z0-9_-]*))?(?:\\.([a-zA-Z_][a-zA-Z0-9_-]*))?")
        private val STYLE_DECL = Regex("(?:^|;)\\s*font-style\\s*:\\s*(italic|oblique|normal)(?:\\s*!important)?\\s*(?=;|$)",
            RegexOption.IGNORE_CASE)

        private fun declaration(body: String): Boolean? =
            STYLE_DECL.findAll(body).lastOrNull()?.groupValues?.get(1)?.let { !it.equals("normal", ignoreCase = true) }

        fun forDocument(bytes: ByteArray, readLocalCss: (String) -> ByteArray?): EpubItalicStyles {
            val sheets = mutableListOf<String>()
            val xml = StrictXml.xhtmlParser(bytes)
            var styleDepth: Int? = null
            var used = 0
            val embedded = StringBuilder()
            fun add(value: String) {
                if (sheets.size < MAX_SHEETS && value.length <= MAX_CSS_CHARS - used) {
                    sheets += value
                    used += value.length
                }
            }
            while (xml.eventType != XmlPullParser.END_DOCUMENT) {
                StrictXml.run { xml.requireNoDocDecl(xml.eventType) }
                when (xml.eventType) {
                    XmlPullParser.START_TAG -> {
                        if (xml.name == "link" && sheets.size < MAX_SHEETS && used < MAX_CSS_CHARS) {
                            val rel = xml.getAttributeValue(null, "rel").orEmpty().lowercase().split(WHITESPACE)
                            val href = xml.getAttributeValue(null, "href").orEmpty().substringBefore('#')
                            if ("stylesheet" in rel && href.isNotBlank() && !href.contains(':') &&
                                !href.startsWith('/') && !href.contains('\\')) {
                                readLocalCss(href)?.takeIf { it.size <= MAX_CSS_CHARS - used }
                                    ?.toString(Charsets.UTF_8)?.let(::add)
                            }
                        } else if (xml.name == "style" && styleDepth == null) {
                            styleDepth = xml.depth
                            embedded.clear()
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (styleDepth != null &&
                        xml.text.length <= MAX_CSS_CHARS - embedded.length) embedded.append(xml.text)
                    XmlPullParser.END_TAG -> if (xml.depth == styleDepth) {
                        add(embedded.toString())
                        styleDepth = null
                    }
                }
                StrictXml.run { xml.nextStrict() }
            }
            val rules = mutableListOf<Rule>()
            for (css in sheets) {
                for (block in CSS_BLOCK.findAll(CSS_COMMENT.replace(css, ""))) {
                    if (rules.size >= MAX_RULES) break
                    val italic = declaration(block.groupValues[2]) ?: continue
                    for (part in block.groupValues[1].split(',')) {
                        if (rules.size >= MAX_RULES) break
                        val sel = SELECTOR.matchEntire(part.trim()) ?: continue
                        val tag = sel.groupValues[1].takeIf(String::isNotEmpty)?.lowercase()
                        val klass = sel.groupValues[2].takeIf(String::isNotEmpty)
                        if (tag == null && klass == null) continue
                        rules += Rule(tag, klass, italic, (if (klass == null) 0 else 10) + (if (tag == null) 0 else 1))
                    }
                }
            }
            return EpubItalicStyles(rules)
        }
    }
}
