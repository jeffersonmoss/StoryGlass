package com.storyglass.narration.importer

import android.content.Context
import android.net.Uri
import com.storyglass.narration.bundle.BundleProvenance
import com.storyglass.narration.bundle.BundleValidator
import com.storyglass.narration.bundle.ProductionTrustedSignerCatalog
import com.storyglass.narration.bundle.StagedBundle
import com.storyglass.narration.persistence.AuthenticatedBundleEntity
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.BundleProvenanceEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDao
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class ProductionInstallCoordinator(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val store: PrivateImportStore = PrivateImportStore(context),
    private val parser: EbookParserRouter = EbookParserRouter(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun install(
        bookUri: Uri,
        bundleUri: Uri?,
        mode: ProductionInstallMode,
        authorization: ProductionImportAuthorization
    ): ImportedEditionEntity = LibraryImportLock.mutex.withLock {
        require((mode == ProductionInstallMode.BOOK_ONLY) == (bundleUri == null))
        val staged = store.stage(context.contentResolver, bookUri)
        val parsed = try { parser.parse(staged) } catch (failure: Throwable) { staged.file.delete(); throw failure }
        var stagedBundle: java.io.File? = null
        var verified: com.storyglass.narration.bundle.IntegrityVerifiedBundle? = null
        try {
            if (mode == ProductionInstallMode.BOOK_WITH_BUNDLE_REQUIRED) {
                stagedBundle = store.stageRaw(context.contentResolver, requireNotNull(bundleUri), "storybundle")
                val validator = BundleValidator(ProductionTrustedSignerCatalog)
                verified = validator.verifyIntegrity(StagedBundle(stagedBundle), parsed.identity)
                validator.authenticate(verified).validatedEditionContext()
            }
            val files = store.publish(parsed)
            var publishedBundle: PrivateImportStore.PublishedBundle? = null
            var activated = false
            try {
                if (authorization.generatedFault == GeneratedInstallFault.AFTER_FILES_BEFORE_DATABASE) error("Generated install fault")
                val now = clock()
                val bookId = "imported:${parsed.identity.editionId}"
                val edition = ImportedEditionEntity(parsed.identity.editionId, bookId, parsed.identity.sourceSha256,
                    parsed.identity.canonicalSha256, parsed.identity.extractionProfile, parsed.identity.canonicalLength,
                    parsed.identity.paragraphCount, files.source.absolutePath, files.canonicalText.absolutePath, now)
                val book = BookEntity(bookId, parsed.title, parsed.identity.canonicalLength,
                    parsed.readingStartOffset ?: 0, now, PRODUCTION_PROVENANCE_MARKER, parsed.author)
                if (verified == null) {
                    withContext(NonCancellable) {
                        dao.publishImportedEdition(book, edition)
                        activated = true
                    }
                } else {
                    val bundleId = Digests.sha256(requireNotNull(stagedBundle))
                    publishedBundle = store.publishBundle(parsed.identity.editionId, requireNotNull(stagedBundle), bundleId)
                    if (authorization.generatedFault == GeneratedInstallFault.AFTER_BUNDLE_FILE_BEFORE_DATABASE) error("Generated install fault")
                    val bundle = AuthenticatedBundleEntity(bundleId, parsed.identity.editionId, bundleId,
                        verified.manifest.signerKeyId, publishedBundle.file.absolutePath, now)
                    // Once Room commits, cancellation must not remove its files.
                    withContext(NonCancellable) {
                        dao.publishImportedEditionWithBundle(book, edition, bundle, verified.provenance.entity(bundleId))
                        activated = true
                    }
                }
                ReadingStartStore(context).record(parsed.identity, parsed.readingStartOffset, false)
                dao.importedEdition(parsed.identity.editionId) ?: error("Published edition missing")
            } catch (failure: Throwable) {
                if (!activated) {
                    publishedBundle?.let(store::discardPublishedBundle)
                    store.discardPublished(parsed.identity.editionId, files)
                }
                throw failure
            }
        } finally {
            stagedBundle?.delete()
            parsed.staged.file.delete()
        }
    }

    private fun BundleProvenance.entity(bundleId: String) = BundleProvenanceEntity(bundleId, edition.editionId,
        sourceBibleSha256, exportProfile, provenanceSchemaVersion, bundleSchemaVersion, provenanceSha256)

    companion object { const val PRODUCTION_PROVENANCE_MARKER = "production-content-addressed-v1" }
}
