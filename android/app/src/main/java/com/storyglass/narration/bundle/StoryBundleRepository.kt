package com.storyglass.narration.bundle

import android.content.Context
import android.net.Uri
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.importer.EditionIdentity
import com.storyglass.narration.importer.PrivateImportStore
import com.storyglass.narration.persistence.AuthenticatedBundleEntity
import com.storyglass.narration.persistence.BundleProvenanceEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.storyglass.narration.importer.LibraryImportLock
import kotlinx.coroutines.sync.withLock

class StoryBundleRepository(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val trustedSigners: TrustedSignerStore = BuildVariantTrustedSignerCatalog,
    private val acceptancePolicy: BundleAcceptancePolicy = BuildVariantBundleAcceptancePolicy,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val store = PrivateImportStore(context)

    suspend fun attach(bookId: String, uri: Uri): AuthenticatedBundleEntity = LibraryImportLock.mutex.withLock {
        val edition = dao.importedEditionForBook(bookId) ?: error("Imported edition required")
        val stagedFile = store.stageRaw(context.contentResolver, uri, "storybundle")
        val staged = StagedBundle(stagedFile)
        try {
            val validator = BundleValidator(trustedSigners)
            val integrity = validator.verifyIntegrity(staged, edition.identity())
            acceptancePolicy.accept(integrity, trustedSigners).validatedEditionContext()
            val bundleId = Digests.sha256(stagedFile)
            val directory = store.editionDirectory(edition.editionId)
            require(directory.isDirectory)
            val finalFile = File(directory, "bundle-$bundleId.storybundle")
            var created = false
            if (finalFile.exists()) {
                require(Digests.sha256(finalFile) == bundleId) { "A different authenticated bundle is already attached" }
                stagedFile.delete()
            } else {
                require(stagedFile.renameTo(finalFile)) { "Atomic bundle publication failed" }
                created = true
            }
            val entity = AuthenticatedBundleEntity(bundleId, edition.editionId, bundleId,
                integrity.manifest.signerKeyId, finalFile.absolutePath, clock())
            val provenance = integrity.provenance.entity(bundleId)
            try { withContext(NonCancellable) { dao.activateAuthenticatedBundle(entity, provenance) } } catch (failure: Throwable) {
                if (created) finalFile.delete()
                throw failure
            }
            // A reader may still hold the old bundle. Retain it until safe cold-process maintenance.
            entity
        } catch (failure: Throwable) {
            stagedFile.delete()
            throw failure
        }
    }

    suspend fun validatedContext(bookId: String): ValidatedEditionContext? = withContext(Dispatchers.IO) {
        val edition = dao.importedEditionForBook(bookId) ?: return@withContext null
        val entity = dao.authenticatedBundle(edition.editionId) ?: return@withContext null
        val file = File(entity.bundlePath)
        if (!file.isFile || !file.toPath().normalize().startsWith(context.noBackupFilesDir.toPath().normalize())) return@withContext null
        if (Digests.sha256(file) != entity.bundleSha256) return@withContext null
        runCatching {
            val validator = BundleValidator(trustedSigners)
            val integrity = validator.verifyIntegrity(StagedBundle(file), edition.identity())
            val stored = dao.bundleProvenance(entity.bundleId) ?: return@runCatching null
            if (stored != integrity.provenance.entity(entity.bundleId)) return@runCatching null
            acceptancePolicy.accept(integrity, trustedSigners).validatedEditionContext()
        }.getOrNull()
    }

    private fun ImportedEditionEntity.identity() = EditionIdentity(
        editionId, sourceSha256, canonicalSha256, extractionProfile, canonicalLength, paragraphCount
    )

    private fun BundleProvenance.entity(bundleId: String) = BundleProvenanceEntity(
        bundleId, edition.editionId, sourceBibleSha256, exportProfile, provenanceSchemaVersion,
        bundleSchemaVersion, provenanceSha256
    )
}
