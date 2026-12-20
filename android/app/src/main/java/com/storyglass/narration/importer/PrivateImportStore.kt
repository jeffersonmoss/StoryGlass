package com.storyglass.narration.importer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.File
import java.io.FileOutputStream
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

class PrivateImportStore(private val context: Context) {
    private val stagingRoot = File(context.noBackupFilesDir, "import-staging")
    private val editionRoot = File(context.noBackupFilesDir, "imported-editions")

    fun stage(resolver: ContentResolver, uri: Uri): StagedBook {
        val sourceName = displayName(resolver, uri)
        val suffix = sourceName.substringAfterLast('.', "book")
            .lowercase()
            .takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) }
            ?: "book"
        return StagedBook(stageRaw(resolver, uri, suffix), sourceName)
    }

    /** Compatibility entry point for the existing generated EPUB fixtures. */
    fun stage(resolver: ContentResolver, uri: Uri, suffix: String): StagedBook {
        val safeSuffix = suffix.lowercase().takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) }
            ?: "book"
        return StagedBook(stageRaw(resolver, uri, safeSuffix), "source.$safeSuffix")
    }

    internal fun stageRaw(resolver: ContentResolver, uri: Uri, suffix: String): File {
        stagingRoot.mkdirs()
        cleanupOrphans()
        val destination = File(stagingRoot, "${UUID.randomUUID()}.$suffix")
        try {
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destination).use { output -> copyBounded(input, output, MAX_SOURCE_BYTES) }
            } ?: throw ImportFailure.Malformed()
            return destination
        } catch (failure: Throwable) {
            destination.delete()
            throw failure
        }
    }

    fun publish(parsed: ParsedEdition): PublishedFiles {
        editionRoot.mkdirs()
        val finalDirectory = editionDirectory(parsed.identity.editionId)
        if (finalDirectory.exists()) {
            val existing = PublishedFiles(
                existingSource(finalDirectory), File(finalDirectory, TEXT_NAME), File(finalDirectory, CHAPTERS_NAME),
                File(finalDirectory, PAGES_NAME), false
            )
            require(Digests.sha256(existing.source) == parsed.identity.sourceSha256)
            require(Digests.sha256(existing.canonicalText) == parsed.identity.canonicalSha256)
            if (readChapterIndex(parsed.identity.editionId, parsed.identity.canonicalSha256, parsed.identity.canonicalLength) == null) {
                publishChapterIndex(parsed.identity, parsed.chapterIndex)
            }
            if (readPageIndex(parsed.identity.editionId, parsed.identity.canonicalSha256, parsed.identity.canonicalLength) == null) {
                publishPageIndex(parsed.identity, parsed.pageIndex)
            }
            parsed.staged.file.delete()
            return existing
        }
        val temporary = File(editionRoot, ".${parsed.identity.editionId}.${UUID.randomUUID()}.partial")
        try {
            require(temporary.mkdir())
            val source = File(temporary, publishedSourceName(parsed.staged.sourceName))
            parsed.staged.file.inputStream().use { input -> FileOutputStream(source).use { copyBounded(input, it, MAX_SOURCE_BYTES) } }
            val text = File(temporary, TEXT_NAME)
            FileOutputStream(text).use { it.write(parsed.canonicalText.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            val chapters = File(temporary, CHAPTERS_NAME)
            FileOutputStream(chapters).use { it.write(ChapterIndexCodec.encode(parsed.identity, parsed.chapterIndex)); it.fd.sync() }
            val pages = File(temporary, PAGES_NAME)
            FileOutputStream(pages).use { it.write(PageIndexCodec.encode(parsed.identity, parsed.pageIndex)); it.fd.sync() }
            require(Digests.sha256(source) == parsed.identity.sourceSha256)
            require(Digests.sha256(text) == parsed.identity.canonicalSha256)
            require(temporary.renameTo(finalDirectory)) { "Atomic edition publication failed" }
            parsed.staged.file.delete()
            return PublishedFiles(
                File(finalDirectory, source.name), File(finalDirectory, TEXT_NAME), File(finalDirectory, CHAPTERS_NAME),
                File(finalDirectory, PAGES_NAME), true
            )
        } catch (failure: Throwable) {
            deleteOwnedTree(temporary)
            throw failure
        }
    }

    fun discardPublished(editionId: String, published: PublishedFiles) {
        if (published.created) deleteOwnedTree(editionDirectory(editionId))
    }

    fun publishBundle(editionId: String, stagedFile: File, bundleId: String): PublishedBundle {
        require(bundleId.matches(Regex("[0-9a-f]{64}")))
        val directory = editionDirectory(editionId)
        require(directory.isDirectory)
        val finalFile = File(directory, "bundle-$bundleId.storybundle")
        if (finalFile.isFile) {
            require(Digests.sha256(finalFile) == bundleId)
            stagedFile.delete()
            return PublishedBundle(finalFile, false)
        }
        require(stagedFile.renameTo(finalFile)) { "Atomic bundle publication failed" }
        return PublishedBundle(finalFile, true)
    }

    fun discardPublishedBundle(bundle: PublishedBundle) {
        if (bundle.created && bundle.file.toPath().normalize().startsWith(editionRoot.toPath().normalize())) bundle.file.delete()
    }

    fun editionDirectory(editionId: String): File {
        require(editionId.matches(Regex("[0-9a-f]{64}")))
        return File(editionRoot, editionId)
    }

    fun readChapterIndex(editionId: String, canonicalSha256: String, canonicalLength: Int): ChapterIndex? {
        val file = File(editionDirectory(editionId), CHAPTERS_NAME)
        if (!file.isFile || !file.toPath().normalize().startsWith(editionRoot.toPath().normalize())) return null
        return ChapterIndexCodec.decode(file.readBytes(), editionId, canonicalSha256, canonicalLength)
    }

    fun publishChapterIndex(identity: EditionIdentity, index: ChapterIndex) {
        val directory = editionDirectory(identity.editionId)
        require(directory.isDirectory)
        val finalFile = File(directory, CHAPTERS_NAME)
        val temporary = File(directory, ".$CHAPTERS_NAME.${UUID.randomUUID()}.partial")
        try {
            FileOutputStream(temporary).use { it.write(ChapterIndexCodec.encode(identity, index)); it.fd.sync() }
            require(ChapterIndexCodec.decode(
                temporary.readBytes(), identity.editionId, identity.canonicalSha256, identity.canonicalLength
            ) != null)
            java.nio.file.Files.move(
                temporary.toPath(), finalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            temporary.delete()
        }
    }

    fun readPageIndex(editionId: String, canonicalSha256: String, canonicalLength: Int): PageIndex? {
        val file = File(editionDirectory(editionId), PAGES_NAME)
        if (!file.isFile || !file.toPath().normalize().startsWith(editionRoot.toPath().normalize())) return null
        return PageIndexCodec.decode(file.readBytes(), editionId, canonicalSha256, canonicalLength)
    }

    fun publishPageIndex(identity: EditionIdentity, index: PageIndex) {
        val directory = editionDirectory(identity.editionId)
        require(directory.isDirectory)
        val finalFile = File(directory, PAGES_NAME)
        val temporary = File(directory, ".$PAGES_NAME.${UUID.randomUUID()}.partial")
        try {
            FileOutputStream(temporary).use { it.write(PageIndexCodec.encode(identity, index)); it.fd.sync() }
            require(PageIndexCodec.decode(
                temporary.readBytes(), identity.editionId, identity.canonicalSha256, identity.canonicalLength
            ) != null)
            java.nio.file.Files.move(
                temporary.toPath(), finalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            temporary.delete()
        }
    }

    fun cleanupOrphans(now: Long = System.currentTimeMillis()) {
        stagingRoot.listFiles()?.filter { now - it.lastModified() > STAGING_MAX_AGE_MS }?.forEach { it.delete() }
        editionRoot.listFiles()?.filter { it.name.startsWith(".") && now - it.lastModified() > STAGING_MAX_AGE_MS }
            ?.forEach(::deleteOwnedTree)
    }

    fun cleanupUnpublishedEditions(publishedEditionIds: Set<String>) {
        editionRoot.listFiles()?.filter { it.isDirectory && it.name.matches(Regex("[0-9a-f]{64}")) && it.name !in publishedEditionIds }
            ?.forEach(::deleteOwnedTree)
    }

    private fun copyBounded(input: java.io.InputStream, output: java.io.OutputStream, limit: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw ImportFailure.TooLarge()
            output.write(buffer, 0, count)
        }
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String {
        val queried = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getString(0)
            }
        }.getOrNull()
        return queried?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: "book"
    }

    private fun existingSource(directory: File): File {
        val candidates = directory.listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith(SOURCE_PREFIX) && it.name !in setOf(TEXT_NAME, CHAPTERS_NAME, PAGES_NAME)
        }
        return candidates.singleOrNull()
            ?: File(directory, LEGACY_SOURCE_NAME).takeIf(File::isFile)
            ?: throw IllegalStateException("Published source is missing")
    }

    private fun publishedSourceName(sourceName: String): String {
        val suffix = sourceName.substringAfterLast('.', "original")
            .lowercase()
            .takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) }
            ?: "original"
        return "$SOURCE_PREFIX$suffix"
    }

    private fun deleteOwnedTree(file: File) {
        if (!file.toPath().normalize().startsWith(editionRoot.toPath().normalize()) &&
            !file.toPath().normalize().startsWith(stagingRoot.toPath().normalize())) return
        file.listFiles()?.forEach(::deleteOwnedTree)
        file.delete()
    }

    data class PublishedFiles(
        val source: File,
        val canonicalText: File,
        val chapterIndex: File,
        val pageIndex: File,
        internal val created: Boolean
    )
    data class PublishedBundle(val file: File, internal val created: Boolean)

    companion object {
        private const val SOURCE_PREFIX = "source."
        private const val LEGACY_SOURCE_NAME = "source.epub"
        private const val TEXT_NAME = "canonical.txt"
        private const val CHAPTERS_NAME = "chapters-v1.json"
        private const val PAGES_NAME = "pages-v1.json"
        private const val MAX_SOURCE_BYTES = 64L * 1024 * 1024
        private const val STAGING_MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}

class EpubImportCoordinator(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val store: PrivateImportStore = PrivateImportStore(context),
    private val parser: EbookParserRouter = EbookParserRouter(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun import(uri: Uri): ImportedEditionEntity = LibraryImportLock.mutex.withLock {
        store.cleanupUnpublishedEditions(dao.importedEditionIds().toSet())
        val staged = store.stage(context.contentResolver, uri)
        val parsed = try { parser.parse(staged) } catch (failure: Throwable) { staged.file.delete(); throw failure }
        val files = store.publish(parsed)
        val now = clock()
        val bookId = "imported:${parsed.identity.editionId}"
        val edition = ImportedEditionEntity(
            editionId = parsed.identity.editionId,
            bookId = bookId,
            sourceSha256 = parsed.identity.sourceSha256,
            canonicalSha256 = parsed.identity.canonicalSha256,
            extractionProfile = parsed.identity.extractionProfile,
            canonicalLength = parsed.identity.canonicalLength,
            paragraphCount = parsed.identity.paragraphCount,
            sourcePath = files.source.absolutePath,
            canonicalTextPath = files.canonicalText.absolutePath,
            importedAtEpochMs = now
        )
        try {
            dao.publishImportedEdition(
                BookEntity(bookId, parsed.title, parsed.identity.canonicalLength, 0, now, IMPORTED_FIXTURE_MARKER, parsed.author), edition
            )
        } catch (failure: Throwable) {
            store.discardPublished(parsed.identity.editionId, files)
            throw failure
        }
        dao.importedEdition(parsed.identity.editionId) ?: error("Published edition missing")
    }

    suspend fun canonicalText(bookId: String): String? {
        val edition = dao.importedEditionForBook(bookId) ?: return null
        return withContext(Dispatchers.IO) {
            val file = File(edition.canonicalTextPath)
            if (!file.isFile || !file.toPath().normalize().startsWith(context.noBackupFilesDir.toPath().normalize())) return@withContext null
            val bytes = file.readBytes()
            if (Digests.sha256(bytes) != edition.canonicalSha256) return@withContext null
            bytes.toString(Charsets.UTF_8).takeIf { it.length == edition.canonicalLength }
        }
    }

    suspend fun readerItalicSpans(bookId: String): List<CanonicalItalicSpan> {
        val edition = dao.importedEditionForBook(bookId) ?: return emptyList()
        if (edition.extractionProfile != ImportProfiles.EPUB_TEXT_V1) return emptyList()
        return withContext(Dispatchers.IO) {
            val file = File(edition.sourcePath)
            val safeRoot = context.noBackupFilesDir.canonicalFile.toPath()
            if (!file.isFile || !file.canonicalFile.toPath().startsWith(safeRoot)) return@withContext emptyList()
            try {
                val parsed = EpubParser().parse(StagedBook(file), captureItalics = true)
                val expected = EditionIdentity(edition.editionId, edition.sourceSha256,
                    edition.canonicalSha256, edition.extractionProfile, edition.canonicalLength, edition.paragraphCount)
                if (parsed.identity == expected) parsed.italicSpans else emptyList()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    suspend fun chapterIndex(bookId: String): ChapterIndex? {
        val edition = dao.importedEditionForBook(bookId) ?: return null
        return withContext(Dispatchers.IO) {
            store.readChapterIndex(edition.editionId, edition.canonicalSha256, edition.canonicalLength)?.let { return@withContext it }
            val source = File(edition.sourcePath)
            if (!source.isFile || !source.toPath().normalize().startsWith(context.noBackupFilesDir.toPath().normalize())) return@withContext null
            if (Digests.sha256(source) != edition.sourceSha256) return@withContext null
            val parsed = parser.parse(StagedBook(source, source.name))
            val expected = EditionIdentity(
                edition.editionId, edition.sourceSha256, edition.canonicalSha256, edition.extractionProfile,
                edition.canonicalLength, edition.paragraphCount
            )
            if (parsed.identity != expected) return@withContext null
            store.publishChapterIndex(parsed.identity, parsed.chapterIndex)
            parsed.chapterIndex
        }
    }

    suspend fun pageIndex(bookId: String): PageIndex? {
        val edition = dao.importedEditionForBook(bookId) ?: return null
        return withContext(Dispatchers.IO) {
            store.readPageIndex(edition.editionId, edition.canonicalSha256, edition.canonicalLength)?.let { return@withContext it }
            val source = File(edition.sourcePath)
            if (!source.isFile || !source.toPath().normalize().startsWith(context.noBackupFilesDir.toPath().normalize())) return@withContext null
            if (Digests.sha256(source) != edition.sourceSha256) return@withContext null
            val parsed = parser.parse(StagedBook(source, source.name))
            val expected = EditionIdentity(
                edition.editionId, edition.sourceSha256, edition.canonicalSha256, edition.extractionProfile,
                edition.canonicalLength, edition.paragraphCount
            )
            if (parsed.identity != expected) return@withContext null
            store.publishPageIndex(parsed.identity, parsed.pageIndex)
            parsed.pageIndex
        }
    }

    companion object { const val IMPORTED_FIXTURE_MARKER = "generated-fixture-import-v1" }
}
