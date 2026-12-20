package com.storyglass.narration.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.os.StatFs
import com.storyglass.narration.audiobook.AudiobookRepository
import com.storyglass.narration.bundle.*
import com.storyglass.narration.persistence.*
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One activation transaction for all .cb components; never resets an existing book's position. */
class CompleteBookImporter(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val store: PrivateImportStore = PrivateImportStore(context),
    private val audio: AudiobookRepository = AudiobookRepository(context, dao),
    private val trustedSigners: TrustedSignerStore = BuildVariantTrustedSignerCatalog,
    private val acceptance: BundleAcceptancePolicy = BuildVariantBundleAcceptancePolicy,
    private val openInput: (Uri) -> InputStream? = context.contentResolver::openInputStream,
    private val clock: () -> Long = System::currentTimeMillis,
    private val beforeActivation: () -> Unit = {},
    private val availableBytes: (File) -> Long = { StatFs(it.absolutePath).availableBytes }
) {
    private data class Content(val manifest: CompleteBookManifest, val parsed: ParsedEdition, val bundle: IntegrityVerifiedBundle?)
    suspend fun install(uri: Uri): ImportedEditionEntity = withContext(Dispatchers.IO) {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "A system content document is required" }
        importMutex.withLock {
            val stagingRoot = File(context.noBackupFilesDir, "complete-book-staging").apply { mkdirs() }
            val staged = File.createTempFile("complete-book-", ".cb", stagingRoot)
            val extracted = Files.createTempDirectory(stagingRoot.toPath(), "complete-book-members-").toFile()
            try {
                val declaredSize = runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
                    }
                }.getOrNull()
                if (declaredSize != null && declaredSize > 0) {
                    require(declaredSize <= CompleteBookManifest.PACKAGE_LIMIT) { "Complete book is too large" }
                    require(availableBytes(stagingRoot) >= declaredSize + 16L * 1024 * 1024) {
                        "Not enough free storage to stage this complete book"
                    }
                }
                openInput(uri)?.use { input ->
                    FileOutputStream(staged).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var count = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            count = Math.addExact(count, read.toLong())
                            if (count > CompleteBookManifest.PACKAGE_LIMIT) throw ImportFailure.TooLarge()
                            output.write(buffer, 0, read)
                        }
                        output.fd.sync()
                    }
                } ?: error("Complete book document is unavailable")
                val content = extract(staged, extracted)
                publish(content, extracted)
            } finally {
                // Only this invocation's standard temporary paths; never another import's files.
                extracted.listFiles()?.forEach(File::delete)
                extracted.delete()
                staged.delete()
            }
        }
    }

    private fun extract(staged: File, destination: File): Content {
        SecureArchive(staged, 5, CompleteBookManifest.PACKAGE_LIMIT, CompleteBookManifest.PACKAGE_LIMIT).use { archive ->
            val manifest = CompleteBookManifest.decode(archive.bytes(CompleteBookManifest.MANIFEST, CompleteBookManifest.MANIFEST_LIMIT))
            require(archive.names == manifest.members.values.map { it.path }.toSet() + CompleteBookManifest.MANIFEST) {
                "Missing or undeclared complete book component"
            }
            val extraSpace = (manifest.members["audiobook"]?.byteLength ?: 0) * 2 +
                manifest.members.filterKeys { it != "audiobook" }.values.sumOf { it.byteLength * 2 } + 16L * 1024 * 1024
            require(availableBytes(destination) >= extraSpace) { "Not enough free storage to import this complete book" }
            fun extractMember(role: String) {
                val member = manifest.members.getValue(role)
                val digest = MessageDigest.getInstance("SHA-256")
                FileOutputStream(File(destination, member.path)).use { output ->
                    val count = archive.copyTo(member.path, output, CompleteBookManifest.limits.getValue(role), digest)
                    require(count == member.byteLength) { "Complete book component size mismatch" }
                    output.fd.sync()
                }
                require(digest.digest().joinToString("") { "%02x".format(it) } == member.sha256) {
                    "Complete book component digest mismatch"
                }
            }
            listOf("book", "storyBible", "storyBundle").filter { it in manifest.members }.forEach(::extractMember)
            val content = validateContent(manifest, destination)
            // Fail cheap identity/authentication checks before reading multi-hour audio.
            if ("audiobook" in manifest.members) extractMember("audiobook")
            return content
        }
    }

    private fun validateContent(manifest: CompleteBookManifest, extracted: File): Content {
        val parsed = EbookParserRouter().parse(StagedBook(File(extracted, manifest.members.getValue("book").path), manifest.sourceName))
        require(parsed.identity == manifest.edition) { "Complete book belongs to a different canonical edition" }
        val bundleMember = manifest.members["storyBundle"] ?: return Content(manifest, parsed, null)
        val bundleFile = File(extracted, bundleMember.path)
        val validator = BundleValidator(trustedSigners)
        val verified = validator.verifyIntegrity(StagedBundle(bundleFile), parsed.identity)
        acceptance.accept(verified, trustedSigners).validatedEditionContext()
        manifest.members["storyBible"]?.let { member ->
            require(verified.provenance.sourceBibleSha256 == Digests.sha256(File(extracted, member.path))) {
                "Story Bible does not match bundle provenance"
            }
        }
        return Content(manifest, parsed, verified)
    }

    private suspend fun publish(content: Content, extracted: File): ImportedEditionEntity {
        val manifest = content.manifest
        val parsed = content.parsed
        val verified = content.bundle
        val now = clock()
        val bookId = "imported:${parsed.identity.editionId}"
        // Audio validation does not need a DB row, only the exact canonical identity.
        val identityEdition = ImportedEditionEntity(parsed.identity.editionId, bookId,
            parsed.identity.sourceSha256, parsed.identity.canonicalSha256, parsed.identity.extractionProfile,
            parsed.identity.canonicalLength, parsed.identity.paragraphCount, "", "", now)
        val prepared = manifest.members["audiobook"]?.let { member ->
            audio.prepareFromFile(identityEdition, File(extracted, member.path),
                dao.audiobookAttachmentForEdition(identityEdition.editionId))
        }
        var published: PrivateImportStore.PublishedFiles? = null
        var publishedBundle: PrivateImportStore.PublishedBundle? = null
        var publishedBible: File? = null
        var activated = false
        try {
            val files = store.publish(parsed).also { published = it }
            val edition = identityEdition.copy(sourcePath = files.source.absolutePath, canonicalTextPath = files.canonicalText.absolutePath)
            val bundle = manifest.members["storyBundle"]?.let { member ->
                store.publishBundle(edition.editionId, File(extracted, member.path), member.sha256).also { publishedBundle = it }
            }
            manifest.members["storyBible"]?.let { member ->
                // Internal hash-addressed companion; never overwrite an existing version during publication.
                val destination = File(store.editionDirectory(edition.editionId), "bible-${member.sha256}.md")
                if (destination.exists()) require(Digests.sha256(destination) == member.sha256)
                else {
                    Files.move(File(extracted, member.path).toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    publishedBible = destination
                }
            }
            val bundleId = manifest.members["storyBundle"]?.sha256
            val bundleEntity = verified?.let { AuthenticatedBundleEntity(requireNotNull(bundleId), edition.editionId,
                bundleId, it.manifest.signerKeyId, requireNotNull(bundle).file.absolutePath, now) }
            val provenance = verified?.provenance?.let { value -> BundleProvenanceEntity(requireNotNull(bundleId), edition.editionId,
                value.sourceBibleSha256, value.exportProfile, value.provenanceSchemaVersion,
                value.bundleSchemaVersion, value.provenanceSha256) }
            return withContext(NonCancellable) {
                beforeActivation()
                val position = manifest.readingPosition
                val start = manifest.readingStartOffset ?: parsed.readingStartOffset
                dao.publishCompleteBook(
                BookEntity(bookId, parsed.title, parsed.identity.canonicalLength, position?.canonicalOffset ?: start ?: 0, now,
                    ProductionInstallCoordinator.PRODUCTION_PROVENANCE_MARKER, parsed.author,
                    manualReadingPosition = position?.manualReadingPosition ?: false,
                    narrationCanonicalOffset = position?.narrationCanonicalOffset),
                edition, bundleEntity, provenance, prepared?.attachment
            )
                activated = true
                ReadingStartStore(context).record(parsed.identity, start, position != null)
            // Cleanup is post-commit only; its failure cannot turn a successful import into rollback.
            // A player may still hold the prior audio. Keep superseded media until a safe maintenance pass.
                if (prepared != null) runCatching { audio.completePrepared(prepared, null) }
                requireNotNull(dao.importedEdition(edition.editionId))
            }
        } finally {
            if (!activated) {
                publishedBible?.delete()
                publishedBundle?.let(store::discardPublishedBundle)
                published?.let { store.discardPublished(parsed.identity.editionId, it) }
                if (prepared != null) audio.discardPrepared(prepared)
            }
        }
    }

    companion object {
        private val importMutex get() = LibraryImportLock.mutex
        fun isCompleteBookDocument(context: Context, uri: Uri): Boolean {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            if (name.endsWith(".cb", ignoreCase = true) || runCatching { context.contentResolver.getType(uri) }.getOrNull() == "application/vnd.storyglass.complete-book") return true
            // Some document providers omit extensions. Our packer puts the bounded manifest first.
            return runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    java.util.zip.ZipInputStream(input).use { zip ->
                        if (zip.nextEntry?.name != CompleteBookManifest.MANIFEST) return@use false
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(1024)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > CompleteBookManifest.MANIFEST_LIMIT) return@use false
                            output.write(buffer, 0, count)
                        }
                        org.json.JSONObject(output.toString(Charsets.UTF_8.name())).optString("schemaVersion") == CompleteBookManifest.SCHEMA
                    }
                } ?: false
            }.getOrDefault(false)
        }
    }
}
