package com.storyglass.narration.importer

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object MiniatureEpub {
    fun create(
        directory: File,
        xhtml: String = validXhtml(),
        extra: Map<String, ByteArray> = emptyMap(),
        container: String = validContainer(),
        packageDocument: String = validPackage()
    ): File {
        val file = File(directory, "generated-${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            val members = linkedMapOf(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to container.toByteArray(),
                "OPS/package.opf" to packageDocument.toByteArray(),
                "OPS/chapter.xhtml" to xhtml.toByteArray()
            ) + extra
            members.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return file
    }

    fun validXhtml() = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body><p>Café   lantern.</p><p>Second
 paragraph.</p></body></html>"""

    fun validContainer() = """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    fun validPackage() = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Generated Café</dc:title></metadata><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter"/></spine></package>"""
}
