package com.storyglass.narration.importer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import com.storyglass.narration.bundle.BuildVariantTrustedSignerCatalog
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.audiobook.AudiobookRepository
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SafCreateDocumentRequest(val mimeType: String, val suggestedName: String)

/** Use the system document picker without retaining access to the source. */
class SafOpenDocumentContract : ActivityResultContract<Array<String>, Uri?>() {
    override fun createIntent(context: Context, input: Array<String>) = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(if (input.size == 1) input.single() else "*/*")
        .putExtra(Intent.EXTRA_MIME_TYPES, input)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

class SafCreateDocumentContract : ActivityResultContract<SafCreateDocumentRequest, Uri?>() {
    override fun createIntent(context: Context, input: SafCreateDocumentRequest) =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mimeType)
            .putExtra(Intent.EXTRA_TITLE, input.suggestedName)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

class SafDocumentCoordinator(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val installCoordinator: ProductionInstallCoordinator = ProductionInstallCoordinator(context, dao),
    private val bundleRepository: StoryBundleRepository = StoryBundleRepository(
        context, dao, BuildVariantTrustedSignerCatalog
    ),
    private val audiobookRepository: AudiobookRepository = AudiobookRepository(context, dao)
) {
    suspend fun importBook(uri: Uri): ImportedEditionEntity = withContext(Dispatchers.IO) {
        requireEnabledDocument(uri)
        val edition = if (CompleteBookImporter.isCompleteBookDocument(context, uri)) {
            CompleteBookImporter(context, dao, audio = audiobookRepository).install(uri)
        } else installCoordinator.install(uri, null, ProductionInstallMode.BOOK_ONLY, BuildVariantImportCapabilities.authorization())
        dao.markImportedBookRecent(edition.bookId, System.currentTimeMillis())
        edition
    }

    suspend fun exportCanonical(bookId: String, uri: Uri): String = withContext(Dispatchers.IO) {
        requireEnabledDocument(uri)
        val edition = dao.importedEditionForBook(bookId) ?: error("Imported edition required")
        val book = dao.book(bookId) ?: error("Imported book required")
        val canonicalFile = File(edition.canonicalTextPath)
        require(canonicalFile.isFile)
        require(canonicalFile.toPath().normalize().startsWith(context.noBackupFilesDir.toPath().normalize()))
        val canonicalBytes = canonicalFile.readBytes()
        require(Digests.sha256(canonicalBytes) == edition.canonicalSha256)
        require(canonicalBytes.toString(Charsets.UTF_8).length == edition.canonicalLength)
        val identity = EditionIdentity(
            edition.editionId, edition.sourceSha256, edition.canonicalSha256, edition.extractionProfile,
            edition.canonicalLength, edition.paragraphCount
        )
        // Older editions may lack the derived sidecar. Rebuild it using
        // the same identity-checked path used when the reader opens.
        val chapterIndex = requireNotNull(EpubImportCoordinator(context, dao).chapterIndex(bookId))
        val packageBytes = canonicalPackage(
            edition, book.title, canonicalBytes, ChapterIndexCodec.encode(identity, chapterIndex)
        )
        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            output.write(packageBytes)
            output.flush()
        } ?: error("System document output unavailable")
        edition.editionId
    }

    suspend fun attachBundle(bookId: String, uri: Uri): String = withContext(Dispatchers.IO) {
        requireEnabledDocument(uri)
        val edition = dao.importedEditionForBook(bookId) ?: error("Imported edition required")
        bundleRepository.attach(bookId, uri)
        requireNotNull(bundleRepository.validatedContext(bookId))
        edition.editionId
    }

    suspend fun attachAudiobook(bookId: String, uri: Uri): String = withContext(Dispatchers.IO) {
        requireEnabledDocument(uri)
        val edition = dao.importedEditionForBook(bookId) ?: error("Imported edition required")
        audiobookRepository.attach(bookId, uri)
        requireNotNull(audiobookRepository.validatedForBook(bookId))
        edition.editionId
    }

    private fun requireEnabledDocument(uri: Uri) {
        check(BuildVariantImportCapabilities.enabled) { "Physical document import is disabled" }
        requireDocumentUri(uri)
    }

    companion object {
        fun requireDocumentUri(uri: Uri) {
            require(uri.scheme == "content" && uri.authority?.isNotBlank() == true) {
                "A system content document is required"
            }
        }

        internal fun canonicalPackage(
            edition: ImportedEditionEntity,
            title: String,
            canonicalBytes: ByteArray,
            chapterIndexBytes: ByteArray? = null
        ): ByteArray {
            val editionBytes = JSONObject()
                .put("editionId", edition.editionId)
                .put("sourceSha256", edition.sourceSha256)
                .put("canonicalSha256", edition.canonicalSha256)
                .put("extractionProfile", edition.extractionProfile)
                .put("canonicalLength", edition.canonicalLength)
                .put("paragraphCount", edition.paragraphCount)
                .toString().toByteArray(Charsets.UTF_8)
            val members = linkedMapOf(
                "edition.json" to editionBytes,
                "canonical.txt" to canonicalBytes,
                "title.txt" to title.toByteArray(Charsets.UTF_8)
            )
            chapterIndexBytes?.let { chapters ->
                require(ChapterIndexCodec.decode(
                    chapters, edition.editionId, edition.canonicalSha256, edition.canonicalLength
                ) != null)
                members["chapters.json"] = chapters
            }
            return ByteArrayOutputStream().use { bytes ->
                ZipOutputStream(bytes).use { zip ->
                    members.forEach { (name, value) ->
                        zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                        zip.write(value)
                        zip.closeEntry()
                    }
                }
                bytes.toByteArray()
            }
        }
    }
}
