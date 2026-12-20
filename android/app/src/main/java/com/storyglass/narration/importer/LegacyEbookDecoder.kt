package com.storyglass.narration.importer

import com.storyglass.narration.importer.mobi.Exth
import com.storyglass.narration.importer.mobi.Kf8Assembler
import com.storyglass.narration.importer.mobi.MobiDoc
import com.storyglass.narration.importer.mobi.MobiDrmException
import com.storyglass.narration.importer.mobi.MobiSection
import com.storyglass.narration.importer.mobi.ResourceLimitException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException

internal object LegacyEbookDecoder {
    @Volatile
    internal var phaseObserver: ((String) -> Unit)? = null

    fun parseMobi(staged: StagedBook): ParsedEdition {
        try {
            traced("open") { MobiDoc.open(staged.file) }.use { doc ->
                val preferred = doc.kf8 ?: doc.mobi6
                val title = title(preferred) ?: title(doc.mobi6) ?: doc.pdb.name
                val documents = if (doc.kf8 != null) {
                    try {
                        decodeKf8(doc.kf8)
                    } catch (failure: ResourceLimitException) {
                        throw failure
                    } catch (failure: Exception) {
                        if (doc.kf8Only) throw failure
                        decodeMobi6(doc.mobi6)
                    }
                } else {
                    decodeMobi6(doc.mobi6)
                }
                return traced("canonicalize") {
                    CommonBookParsers().buildDecodedHtml(
                        staged,
                        title,
                        ImportProfiles.MOBI_TEXT_V1,
                        documents,
                        author(preferred) ?: author(doc.mobi6)
                    )
                }
            }
        } catch (_: MobiDrmException) {
            throw ImportFailure.DrmProtected()
        } catch (_: ResourceLimitException) {
            throw ImportFailure.TooLarge()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: ImportFailure) {
            throw failure
        } catch (_: Throwable) {
            throw ImportFailure.Malformed(MalformedStage.NATIVE_DECODER)
        }
    }

    fun parseLit(staged: StagedBook): ParsedEdition {
        val bytes = staged.file.inputStream().use { it.readAtMost(LIT_DRM_SCAN_BYTES) }
        if (!bytes.startsWithBytes("ITOLITLS".toByteArray(Charsets.US_ASCII))) {
            throw ImportFailure.Malformed(MalformedStage.NATIVE_DECODER)
        }
        val markerText = bytes.toString(Charsets.ISO_8859_1)
        if (LIT_DRM_MARKERS.any { markerText.contains(it, ignoreCase = true) }) {
            throw ImportFailure.DrmProtected()
        }
        throw ImportFailure.Unsupported(
            "This DRM-free LIT variant is not yet handled by the installed decoder."
        )
    }

    private fun decodeMobi6(section: MobiSection): List<Document> {
        val assembled = traced("assemble") { section.assembleText() }
        val decoded = traced("decode") {
            decode(assembled, section.mobi?.charset ?: Charsets.UTF_8)
        }
        val html = traced("pagebreaks") { decoded.replace(MBP_PAGEBREAK, "<h2>Section</h2>") }
        return listOf(parseHtml(html))
    }

    private fun decodeKf8(section: MobiSection): List<Document> {
        val raw = section.assembleText()
        return Kf8Assembler.assemble(section, raw).parts.sortedBy { it.index }.map { part ->
            parseHtml(decode(part.bytes, Charsets.UTF_8))
        }
    }

    private fun parseHtml(value: String): Document {
        val parser = Parser.htmlParser().setMaxDepth(256)
        return traced("jsoup_parse") { Jsoup.parse(value, "", parser) }.also {
            traced("jsoup_cleanup") {
                it.select("script,style,noscript,template,svg,math,canvas,[hidden]").remove()
            }
        }
    }

    private inline fun <T> traced(name: String, action: () -> T): T {
        val observer = phaseObserver ?: return action()
        observer("$name:start")
        val started = System.nanoTime()
        return try {
            action()
        } finally {
            observer("$name:end:${(System.nanoTime() - started) / 1_000_000}")
        }
    }

    private fun title(section: MobiSection): String? {
        val charset = section.mobi?.charset ?: Charsets.UTF_8
        return section.exth.string(Exth.UPDATED_TITLE, charset)
            ?: section.mobi?.fullName
    }

    private fun author(section: MobiSection): String? {
        val charset = section.mobi?.charset ?: Charsets.UTF_8
        return section.exth.strings(Exth.AUTHOR, charset)
            .joinToString(", ")
            .takeIf(String::isNotBlank)
    }

    private fun decode(bytes: ByteArray, preferred: Charset): String {
        fun strict(charset: Charset): String = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
        return runCatching { strict(preferred) }
            .recoverCatching { strict(Charsets.UTF_8) }
            .getOrElse { Charset.forName("windows-1252").decode(ByteBuffer.wrap(bytes)).toString() }
    }

    private val MBP_PAGEBREAK = Regex("(?is)<mbp:pagebreak\\b[^>]*?/?>")
    private val LIT_DRM_MARKERS = listOf("/DRMStorage/", "DRMSealed", "EbEncryptDS")
    private const val LIT_DRM_SCAN_BYTES = 4 * 1024 * 1024

    private fun ByteArray.startsWithBytes(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
}
