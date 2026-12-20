package com.storyglass.narration.importer

import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal class SecureArchive(
    private val file: File,
    private val maxEntries: Int,
    private val maxEntryBytes: Long,
    private val maxTotalBytes: Long,
    private val maxCompressionRatio: Long = 100
) : AutoCloseable {
    private val zip = ZipFile(file)
    private val entriesByName: Map<String, ZipEntry>

    init {
        try {
        rejectEncryptedZip(file, maxEntries)
        val entries = zip.entries().asSequence().toList()
        if (entries.size > maxEntries) throw ImportFailure.TooLarge()
        var total = 0L
        val result = linkedMapOf<String, ZipEntry>()
        val collisionKeys = mutableSetOf<String>()
        entries.forEach { entry ->
            val normalized = if (entry.isDirectory) {
                if (entry.size != 0L) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
                normalizePath(entry.name.dropLast(1))
            } else {
                normalizePath(entry.name)
            }
            if (!collisionKeys.add(normalized.lowercase(java.util.Locale.ROOT))) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
            if (entry.size < 0 || entry.compressedSize < 0 || entry.size > maxEntryBytes) throw ImportFailure.TooLarge()
            total = Math.addExact(total, entry.size)
            if (total > maxTotalBytes) throw ImportFailure.TooLarge()
            if (entry.size > 0 && entry.compressedSize == 0L) throw ImportFailure.TooLarge()
            if (entry.compressedSize > 0 && entry.size / entry.compressedSize > maxCompressionRatio) throw ImportFailure.TooLarge()
            if (!entry.isDirectory && result.put(normalized, entry) != null) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
        }
        entriesByName = result
        } catch (failure: Throwable) {
            zip.close()
            throw failure
        }
    }

    val names: Set<String> get() = entriesByName.keys

    fun bytes(path: String, requestedLimit: Long = maxEntryBytes): ByteArray {
        val entry = entriesByName[normalizePath(path)] ?: throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
        if (entry.isDirectory) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
        val limit = minOf(maxEntryBytes, requestedLimit)
        if (entry.size > limit || entry.size > Int.MAX_VALUE) throw ImportFailure.TooLarge()
        return zip.getInputStream(entry).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit || total > entry.size) throw ImportFailure.TooLarge()
                output.write(buffer, 0, count)
            }
            if (total != entry.size) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_CONTENT)
            output.toByteArray()
        }
    }

    fun copyTo(
        path: String,
        output: java.io.OutputStream,
        requestedLimit: Long = maxEntryBytes,
        digest: MessageDigest? = null
    ): Long {
        val entry = entriesByName[normalizePath(path)] ?: throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
        if (entry.isDirectory) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
        val limit = minOf(maxEntryBytes, requestedLimit)
        if (entry.size > limit) throw ImportFailure.TooLarge()
        return zip.getInputStream(entry).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit || total > entry.size) throw ImportFailure.TooLarge()
                output.write(buffer, 0, count)
                digest?.update(buffer, 0, count)
            }
            if (total != entry.size) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_CONTENT)
            total
        }
    }

    override fun close() = zip.close()

    companion object {
        fun normalizePath(raw: String): String {
            val nfc = Normalizer.normalize(raw.replace('\\', '/'), Normalizer.Form.NFC)
            if (nfc.isBlank() || nfc.startsWith('/') || nfc.contains('\u0000')) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
            val parts = nfc.split('/')
            if (parts.any { it.isBlank() || it == "." || it == ".." }) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
            return parts.joinToString("/")
        }

        fun resolve(basePath: String, relative: String): String {
            // References are URI paths, whereas ZIP member names are literal.
            // Decode once before applying the existing root/traversal checks;
            // unlike form decoding, a literal '+' must stay a plus sign.
            val path = decodeReferencePath(relative.substringBefore('#').substringBefore('?')).replace('\\', '/')
            if (path.contains(Regex("^[A-Za-z][A-Za-z0-9+.-]*:")) || path.startsWith('/')) throw ImportFailure.Unsupported()
            val base = basePath.substringBeforeLast('/', "")
            val stack = if (base.isBlank()) mutableListOf() else base.split('/').toMutableList()
            path.split('/').forEach {
                when (it) {
                    "", "." -> Unit
                    ".." -> if (stack.isEmpty()) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH) else stack.removeAt(stack.lastIndex)
                    else -> stack += it
                }
            }
            return normalizePath(stack.joinToString("/"))
        }

        private fun decodeReferencePath(raw: String): String = buildString {
            var cursor = 0
            while (cursor < raw.length) {
                if (raw[cursor] != '%') {
                    append(raw[cursor++])
                    continue
                }
                val bytes = ByteArrayOutputStream()
                while (cursor < raw.length && raw[cursor] == '%') {
                    if (cursor + 2 >= raw.length) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
                    val high = raw[cursor + 1].digitToIntOrNull(16)
                    val low = raw[cursor + 2].digitToIntOrNull(16)
                    if (high == null || low == null) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
                    bytes.write(high * 16 + low)
                    cursor += 3
                }
                val decoded = try {
                    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes.toByteArray()))
                } catch (_: java.nio.charset.CharacterCodingException) {
                    throw ImportFailure.Malformed(MalformedStage.ARCHIVE_PATH)
                }
                append(decoded)
            }
        }

        private fun rejectEncryptedZip(file: File, maximumEntries: Int) {
            java.io.RandomAccessFile(file, "r").use { input ->
                fun malformed(): Nothing = throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
                fun u16() = java.lang.Short.toUnsignedInt(java.lang.Short.reverseBytes(input.readShort()))
                fun u32() = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
                fun u64(): Long = java.lang.Long.reverseBytes(input.readLong()).also { if (it < 0) malformed() }
                // EOCD is at most 65,557 bytes from EOF. Never scan compressed/audio payload bytes.
                val size = input.length()
                var eocd = size - 22
                val minimum = maxOf(0, size - 65_557)
                while (eocd >= minimum) {
                    input.seek(eocd)
                    if (u32() == 0x06054b50L) {
                        input.seek(eocd + 20)
                        if (eocd + 22 + u16() == size) break
                    }
                    eocd--
                }
                if (eocd < minimum) malformed()
                input.seek(eocd + 4)
                if (u16() != 0 || u16() != 0) malformed() // no split archives
                val onDisk = u16()
                var count = u16().toLong()
                var centralSize = u32()
                var centralStart = u32()
                if (count == 65_535L || centralSize == 0xffffffffL || centralStart == 0xffffffffL) {
                    if (eocd < 20) malformed()
                    input.seek(eocd - 20)
                    if (u32() != 0x07064b50L || u32() != 0L) malformed()
                    val zip64Position = u64()
                    if (u32() != 1L || zip64Position > eocd - 56) malformed()
                    input.seek(zip64Position)
                    if (u32() != 0x06064b50L || u64() < 44) malformed()
                    input.skipBytes(4)
                    if (u32() != 0L || u32() != 0L) malformed()
                    val diskCount = u64()
                    count = u64()
                    if (diskCount != count) malformed()
                    centralSize = u64()
                    centralStart = u64()
                } else if (onDisk.toLong() != count) malformed()
                if (count > maximumEntries) throw ImportFailure.TooLarge()
                if (centralStart > eocd || centralSize > eocd - centralStart || count > centralSize / 46) malformed()
                val centralEnd = centralStart + centralSize
                var offset = centralStart
                repeat(count.toInt()) {
                    if (offset > centralEnd - 46) malformed()
                    input.seek(offset)
                    if (u32() != 0x02014b50L) malformed()
                    input.skipBytes(4)
                    val flags = u16()
                    if (flags and 1 != 0 || flags and 64 != 0) throw ImportFailure.Unsupported()
                    input.skipBytes(18)
                    val nameLength = u16()
                    val extraLength = u16()
                    val commentLength = u16()
                    if (u16() != 0) malformed()
                    input.skipBytes(6)
                    var localOffset = u32()
                    val name = ByteArray(nameLength).also(input::readFully)
                    val extra = ByteArray(extraLength).also(input::readFully)
                    if (localOffset == 0xffffffffL) {
                        // ZIP64 values appear only for fields whose 32-bit central value is a sentinel.
                        input.seek(offset + 20)
                        val compressed = u32()
                        val uncompressed = u32()
                        val buffer = java.nio.ByteBuffer.wrap(extra).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        var found = false
                        while (buffer.remaining() >= 4) {
                            val tag = java.lang.Short.toUnsignedInt(buffer.short)
                            val length = java.lang.Short.toUnsignedInt(buffer.short)
                            if (length > buffer.remaining()) malformed()
                            if (tag == 1) {
                                val skip = (if (uncompressed == 0xffffffffL) 8 else 0) + (if (compressed == 0xffffffffL) 8 else 0)
                                if (length < skip + 8) malformed()
                                buffer.position(buffer.position() + skip)
                                localOffset = buffer.long
                                if (localOffset < 0) malformed()
                                found = true
                                break
                            }
                            buffer.position(buffer.position() + length)
                        }
                        if (!found) malformed()
                    }
                    if (localOffset > centralStart - 30) malformed()
                    input.seek(localOffset)
                    if (u32() != 0x04034b50L) malformed()
                    input.skipBytes(2)
                    val localFlags = u16()
                    if (localFlags and 1 != 0 || localFlags and 64 != 0) throw ImportFailure.Unsupported()
                    if (localFlags != flags) malformed()
                    input.skipBytes(18)
                    val localNameLength = u16()
                    val localExtraLength = u16()
                    if (localOffset + 30 + localNameLength + localExtraLength > centralStart) malformed()
                    val localName = ByteArray(localNameLength).also(input::readFully)
                    if (!name.contentEquals(localName)) malformed()
                    offset += 46L + nameLength + extraLength + commentLength
                }
                if (offset != centralEnd) malformed()
            }
        }
    }
}
