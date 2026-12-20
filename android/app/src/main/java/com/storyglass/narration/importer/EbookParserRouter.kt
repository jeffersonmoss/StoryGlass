package com.storyglass.narration.importer

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipFile

enum class EbookFormat {
    EPUB,
    MOBI,
    LIT,
    FB2,
    HTML,
    MARKDOWN,
    TXT,
    RTF,
    DOCX,
    ODT
}

class EbookParserRouter(
    private val epubParser: EpubParser = EpubParser(),
    private val commonParsers: CommonBookParsers = CommonBookParsers()
) {
    fun parse(staged: StagedBook): ParsedEdition = when (detect(staged)) {
        EbookFormat.EPUB -> epubParser.parse(staged)
        EbookFormat.FB2 -> commonParsers.parseFb2(staged)
        EbookFormat.HTML -> commonParsers.parseHtml(staged)
        EbookFormat.MARKDOWN -> commonParsers.parseMarkdown(staged)
        EbookFormat.TXT -> commonParsers.parseText(staged)
        EbookFormat.RTF -> commonParsers.parseRtf(staged)
        EbookFormat.DOCX -> commonParsers.parseDocx(staged)
        EbookFormat.ODT -> commonParsers.parseOdt(staged)
        EbookFormat.MOBI -> LegacyEbookDecoder.parseMobi(staged)
        EbookFormat.LIT -> LegacyEbookDecoder.parseLit(staged)
    }

    fun detect(staged: StagedBook): EbookFormat = EbookFormatDetector.detect(staged.file, staged.sourceName)
}

internal object EbookFormatDetector {
    fun detect(file: File, sourceName: String): EbookFormat {
        if (!file.isFile) throw ImportFailure.Malformed(MalformedStage.FORMAT)
        val header = file.inputStream().use { it.readAtMost(HEADER_BYTES) }
        val extension = sourceName.substringAfterLast('.', "").lowercase(Locale.ROOT)

        if (header.startsWithBytes("%PDF-")) {
            throw ImportFailure.Unsupported("PDF import is paused until its separate pipeline is enabled.")
        }
        if (header.startsWithBytes("ITOLITLS")) return EbookFormat.LIT
        if (isMobi(header)) return EbookFormat.MOBI
        if (header.startsWithBytes("{\\rtf")) return EbookFormat.RTF
        if (header.startsWithBytes("PK\u0003\u0004")) return detectZip(file, sourceName)

        val prefix = decodePrefix(header)
        val lower = prefix.lowercase(Locale.ROOT)
        if ("<fictionbook" in lower || Regex("<[^>]*:fictionbook\\b").containsMatchIn(lower)) return EbookFormat.FB2
        if (extension in setOf("html", "htm", "xhtml") || "<html" in lower || "<!doctype html" in lower) {
            return EbookFormat.HTML
        }
        if (extension in setOf("md", "markdown", "mdown", "mkd")) return EbookFormat.MARKDOWN
        if (extension in setOf("txt", "text", "log")) return EbookFormat.TXT
        if (extension in setOf("mobi", "prc", "pdb", "palmdoc", "azw", "azw3", "kf8")) return EbookFormat.MOBI
        if (extension == "lit") return EbookFormat.LIT
        if (extension == "fb2") return EbookFormat.FB2
        if (extension == "rtf") return EbookFormat.RTF
        if (looksLikeText(header)) return EbookFormat.TXT
        throw ImportFailure.Unsupported()
    }

    private fun detectZip(file: File, sourceName: String): EbookFormat = try {
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
            when {
                names.any { it.equals("META-INF/container.xml", ignoreCase = true) } -> EbookFormat.EPUB
                names.any { it.equals("word/document.xml", ignoreCase = true) } -> EbookFormat.DOCX
                names.any { it.equals("content.xml", ignoreCase = true) } -> EbookFormat.ODT
                names.count { it.endsWith(".fb2", ignoreCase = true) } == 1 -> EbookFormat.FB2
                sourceName.endsWith(".fb2.zip", ignoreCase = true) -> EbookFormat.FB2
                else -> throw ImportFailure.Unsupported("This archive does not contain a supported textual book.")
            }
        }
    } catch (failure: ImportFailure) {
        throw failure
    } catch (_: Throwable) {
        throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
    }

    private fun isMobi(header: ByteArray): Boolean {
        if (header.size >= 68 && header.copyOfRange(60, 68).contentEquals("BOOKMOBI".toByteArray())) return true
        if (header.size >= 68 && header.copyOfRange(60, 68).contentEquals("TEXtREAd".toByteArray())) return true
        if (header.size >= 68 && header.copyOfRange(64, 68).contentEquals("MOBI".toByteArray())) return true
        return false
    }

    private fun decodePrefix(bytes: ByteArray): String = when {
        bytes.startsWith(byteArrayOf(0xff.toByte(), 0xfe.toByte())) ->
            Charsets.UTF_16LE.decode(ByteBuffer.wrap(bytes, 2, bytes.size - 2)).toString()
        bytes.startsWith(byteArrayOf(0xfe.toByte(), 0xff.toByte())) ->
            Charsets.UTF_16BE.decode(ByteBuffer.wrap(bytes, 2, bytes.size - 2)).toString()
        else -> bytes.toString(Charsets.UTF_8)
    }

    private fun looksLikeText(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        if (bytes.startsWith(byteArrayOf(0xff.toByte(), 0xfe.toByte())) ||
            bytes.startsWith(byteArrayOf(0xfe.toByte(), 0xff.toByte()))) return true
        val decoded = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull() ?: return false
        if ('\u0000' in decoded) return false
        val meaningful = decoded.count { it == '\n' || it == '\r' || it == '\t' || !it.isISOControl() }
        return meaningful.toDouble() / decoded.length.coerceAtLeast(1) >= 0.95
    }

    private fun ByteArray.startsWithBytes(value: String): Boolean = startsWith(value.toByteArray(Charsets.ISO_8859_1))
    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private const val HEADER_BYTES = 64 * 1024
}
