package com.storyglass.narration.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SecureArchiveTest {
    @Test fun conventionalExplicitDirectoriesAreCountedReservedAndNotReadable() {
        val archive = zip(
            "META-INF/" to byteArrayOf(),
            "OPS/" to byteArrayOf(),
            "OPS/chapter.xhtml" to "generated".toByteArray()
        )
        SecureArchive(archive, 3, 1024, 2048).use { secure ->
            assertEquals(setOf("OPS/chapter.xhtml"), secure.names)
            assertEquals("generated", secure.bytes("OPS/chapter.xhtml").decodeToString())
            assertMalformed { secure.bytes("OPS") }
        }
        assertFailure<ImportFailure.TooLarge> { SecureArchive(archive, 2, 1024, 2048) }
    }

    @Test fun directoryMustBeExactlyZeroLengthAndHaveOneSafeTerminalSlash() {
        assertMalformed { SecureArchive(zip("OPS/" to "x".toByteArray()), 4, 1024, 2048) }
        listOf("/", "../", "./", "OPS//", "OPS/../", "OPS\\").forEach { name ->
            assertMalformed { SecureArchive(zip(name to byteArrayOf()), 4, 1024, 2048) }
        }
    }

    @Test fun directoriesReserveCaseInsensitiveAndNfcCollisionKeys() {
        listOf(
            listOf("OPS/" to byteArrayOf(), "ops" to byteArrayOf()),
            listOf("Cafe\u0301/" to byteArrayOf(), "Caf\u00e9/item" to byteArrayOf(), "Caf\u00e9" to byteArrayOf())
        ).forEach { entries -> assertMalformed { SecureArchive(zip(*entries.toTypedArray()), 8, 1024, 2048) } }
    }

    @Test fun malformedFilePathsAndArchiveBoundsRemainRejected() {
        listOf("/file", "../file", "./file", "OPS//file", "OPS/../file").forEach { name ->
            assertMalformed { SecureArchive(zip(name to byteArrayOf()), 4, 1024, 2048) }
        }
        assertFailure<ImportFailure.TooLarge> {
            SecureArchive(zip("OPS/file" to ByteArray(32)), 4, 16, 64)
        }
    }

    @Test fun archiveFailuresExposeOnlyFixedContentFreeStages() {
        val pathFailure = failure<ImportFailure.Malformed> {
            SecureArchive(zip("../generated" to byteArrayOf()), 4, 1024, 2048)
        }
        val missingFailure = SecureArchive(zip("generated" to byteArrayOf()), 4, 1024, 2048).use { secure ->
            failure<ImportFailure.Malformed> { secure.bytes("missing") }
        }
        assertEquals(MalformedStage.ARCHIVE_PATH, pathFailure.stage)
        assertEquals(MalformedStage.ARCHIVE_ENTRY, missingFailure.stage)
        assertTrue(pathFailure.message.orEmpty().contains("validated safely"))
        assertTrue(missingFailure.message.orEmpty().contains("validated safely"))
    }

    @Test fun boundedStreamingCopyMatchesEntryWithoutMaterializingIt() {
        val expected = ByteArray(4_096) { (it % 251).toByte() }
        SecureArchive(zip("audio/generated.opus" to expected), 2, 8_192, 8_192).use { secure ->
            val output = ByteArrayOutputStream()
            assertEquals(expected.size.toLong(), secure.copyTo("audio/generated.opus", output, 4_096))
            assertTrue(expected.contentEquals(output.toByteArray()))
            assertFailure<ImportFailure.TooLarge> {
                secure.copyTo("audio/generated.opus", ByteArrayOutputStream(), 4_095)
            }
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): File {
        val file = Files.createTempFile("storyglass-secure-archive", ".zip").toFile()
        ZipOutputStream(file.outputStream()).use { output ->
            entries.forEach { (name, bytes) ->
                output.putNextEntry(ZipEntry(name))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return file
    }

    @Test fun storedZip64MetadataDoesNotScanPayloadAndReadsExactMember() {
        val archive = zip64()
        try {
            SecureArchive(archive, 2, 1024, 2048).use { secure ->
                assertEquals("generated", secure.bytes("book.txt").decodeToString())
            }
        } finally { archive.delete() }
    }

    @Test fun localHeaderNameMismatchAndEncryptionFlagRemainRejected() {
        val mismatch = zip64(localName = "fake.txt")
        val encrypted = zip64(localFlags = 1)
        try {
            assertMalformed { SecureArchive(mismatch, 2, 1024, 2048) }
            assertFailure<ImportFailure.Unsupported> { SecureArchive(encrypted, 2, 1024, 2048) }
        } finally { mismatch.delete(); encrypted.delete() }
    }

    /** Small archive exercising ZIP64 central offset/size sentinels and EOCD without a multi-GB fixture. */
    private fun zip64(localName: String = "book.txt", localFlags: Int = 0): File {
        val data = "generated".toByteArray()
        val name = "book.txt".toByteArray()
        val local = localName.toByteArray()
        val crc = java.util.zip.CRC32().apply { update(data) }.value
        val output = ByteArrayOutputStream()
        fun number(value: Long, bytes: Int) { repeat(bytes) { output.write((value ushr (it * 8)).toInt() and 255) } }
        number(0x04034b50, 4); number(45, 2); number(localFlags.toLong(), 2)
        number(0, 2); number(0, 2); number(0, 2); number(crc, 4)
        number(0xffffffffL, 4); number(0xffffffffL, 4); number(local.size.toLong(), 2); number(20, 2)
        output.write(local); number(1, 2); number(16, 2); number(data.size.toLong(), 8); number(data.size.toLong(), 8)
        output.write(data)
        val centralStart = output.size().toLong()
        number(0x02014b50, 4); number(45, 2); number(45, 2); number(0, 2)
        number(0, 2); number(0, 2); number(0, 2); number(crc, 4)
        number(0xffffffffL, 4); number(0xffffffffL, 4); number(name.size.toLong(), 2); number(28, 2)
        number(0, 2); number(0, 2); number(0, 2); number(0, 4); number(0xffffffffL, 4)
        output.write(name); number(1, 2); number(24, 2)
        number(data.size.toLong(), 8); number(data.size.toLong(), 8); number(0, 8)
        val centralSize = output.size() - centralStart
        val zip64Start = output.size().toLong()
        number(0x06064b50, 4); number(44, 8); number(45, 2); number(45, 2)
        number(0, 4); number(0, 4); number(1, 8); number(1, 8); number(centralSize, 8); number(centralStart, 8)
        number(0x07064b50, 4); number(0, 4); number(zip64Start, 8); number(1, 4)
        number(0x06054b50, 4); number(0, 2); number(0, 2); number(65535, 2); number(65535, 2)
        number(0xffffffffL, 4); number(0xffffffffL, 4); number(0, 2)
        return Files.createTempFile("storyglass-zip64-metadata-", ".zip").toFile().apply { writeBytes(output.toByteArray()) }
    }

    private fun assertMalformed(block: () -> Unit) = assertFailure<ImportFailure.Malformed>(block)

    private inline fun <reified T : Throwable> assertFailure(noinline block: () -> Unit) {
        failure<T>(block)
    }

    private inline fun <reified T : Throwable> failure(noinline block: () -> Unit): T {
        val caught = runCatching(block).exceptionOrNull() ?: fail("Expected ${T::class.java.simpleName}")
        assertTrue("Expected ${T::class.java.simpleName}, got ${caught::class.java.simpleName}", caught is T)
        return caught as T
    }
}
