package com.storyglass.narration.audiobook

import android.content.Context
import android.net.Uri
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.importer.ImportFailure
import com.storyglass.narration.importer.MalformedStage
import com.storyglass.narration.importer.SecureArchive
import com.storyglass.narration.persistence.AudiobookAttachmentEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import com.storyglass.narration.importer.LibraryImportLock
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Atomic, edition-bound importer for codec-neutral .storyaudio packages. */
class AudiobookRepository(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val openInput: (Uri) -> InputStream? = context.contentResolver::openInputStream
) {
    internal class PreparedAudiobook internal constructor(
        val attachment: AudiobookAttachmentEntity,
        internal val edition: ImportedEditionEntity,
        internal val validated: ValidatedAudiobookAttachment,
        internal val createdRoot: File?
    )

    private data class StagedPackage(val file: File, val packageSha256: String)

    private data class ValidationKey(
        val audiobookId: String,
        val packageSha256: String,
        val manifestSha256: String,
        val manifestSchemaVersion: String,
        val storageRootPath: String,
        val totalDurationMs: Long,
        val trackCount: Int,
        val cueCount: Int,
        val editionId: String,
        val canonicalSha256: String,
        val canonicalLength: Int,
        val bookId: String
    )

    private val storageRoot = File(context.noBackupFilesDir, "audiobooks")
    private val stagingRoot = File(context.noBackupFilesDir, "audiobook-staging")
    private val validationCache = mutableMapOf<ValidationKey, ValidatedAudiobookAttachment>()

    suspend fun attach(bookId: String, uri: Uri): AudiobookAttachmentEntity = LibraryImportLock.mutex.withLock {
        require(uri.scheme == "content" && uri.authority?.isNotBlank() == true) {
            "A system content document is required"
        }
        val edition = dao.importedEditionForBook(bookId) ?: error("Imported edition required")
        val staged = stage(uri)
        try {
            val previous = dao.audiobookAttachmentForEdition(edition.editionId)
            val prepared = prepareFromFile(edition, staged.file, previous)
            withContext(NonCancellable) {
                try {
                    dao.activateAudiobookAttachment(prepared.attachment)
                } catch (failure: Throwable) {
                    discardPrepared(prepared)
                    throw failure
                }
                completePrepared(prepared, previous)
            }
            prepared.attachment
        } finally {
            staged.file.delete()
        }
    }

    internal fun prepareFromFile(
        edition: ImportedEditionEntity,
        packageFile: File,
        existingAttachment: AudiobookAttachmentEntity? = null
    ): PreparedAudiobook {
        require(packageFile.length() in 1..MAX_PACKAGE_BYTES)
        val packageSha = packageFile.inputStream().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            digestHex(digest.digest())
        }
        SecureArchive(
            packageFile, AudiobookCueContract.MAX_TRACKS + 1, AudiobookCueContract.MAX_TRACK_BYTES,
            AudiobookCueContract.MAX_TOTAL_AUDIO_BYTES + AudiobookCueContract.MAX_MANIFEST_BYTES
        ).use { archive ->
                val manifestBytes = archive.bytes(
                    ValidatedAudiobookAttachment.MANIFEST_NAME,
                    AudiobookCueContract.MAX_MANIFEST_BYTES.toLong()
                )
                val manifest = AudiobookCueManifestCodec.decode(
                    manifestBytes, edition.editionId, edition.canonicalSha256, edition.canonicalLength
                ) ?: throw ImportFailure.Malformed(MalformedStage.ARCHIVE_CONTENT)
                require(manifest.generationTiming?.sourceSha256?.let { it == edition.sourceSha256 } != false)
                val expectedMembers = manifest.tracks.map(AudiobookTrack::relativePath).toSet() +
                    ValidatedAudiobookAttachment.MANIFEST_NAME
                if (archive.names != expectedMembers) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_ENTRY)
                val manifestSha = Digests.sha256(manifestBytes)
                val existingValidation = existingAttachment?.takeIf {
                    it.editionId == edition.editionId && it.manifestSha256 == manifestSha
                }?.let {
                    ValidatedAudiobookAttachment.fromPrivateStorage(it, edition, context.noBackupFilesDir)
                }
                if (existingValidation != null) {
                    verifyIncomingTracks(archive, manifest)
                    return PreparedAudiobook(requireNotNull(existingAttachment), edition, existingValidation, null)
                }
                val finalRoot = File(storageRoot, packageSha)
                val temporary = File(storageRoot, ".$packageSha.${UUID.randomUUID()}.partial")
                var created = false
                try {
                    storageRoot.mkdirs()
                    if (!finalRoot.exists()) {
                        require(temporary.mkdir()) { "Audiobook staging directory unavailable" }
                        writeAndSync(File(temporary, ValidatedAudiobookAttachment.MANIFEST_NAME), manifestBytes)
                        verifyIncomingTracks(archive, manifest, temporary)
                        Files.move(temporary.toPath(), finalRoot.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        created = true
                    } else {
                        verifyIncomingTracks(archive, manifest)
                    }
                    val entity = AudiobookAttachmentEntity(
                        packageSha, edition.editionId, packageSha, manifestSha,
                        manifest.schemaVersion, finalRoot.absolutePath, manifest.totalDurationMs,
                        manifest.tracks.size, manifest.cues.size, clock()
                    )
                    val validated = requireNotNull(
                        if (created) ValidatedAudiobookAttachment.fromVerifiedPrivateStorage(
                            entity, edition, context.noBackupFilesDir, manifest, manifestBytes
                        ) else ValidatedAudiobookAttachment.fromPrivateStorage(
                            entity, edition, context.noBackupFilesDir
                        )
                    ) { "Published audiobook failed validation" }
                    return PreparedAudiobook(entity, edition, validated, if (created) finalRoot else null)
                } catch (failure: Throwable) {
                    if (created) deleteOwnedTree(finalRoot)
                    throw failure
                } finally {
                    deleteOwnedTree(temporary)
                }
        }
    }

    internal fun discardPrepared(prepared: PreparedAudiobook) {
        prepared.createdRoot?.let(::deleteOwnedTree)
    }

    internal fun completePrepared(prepared: PreparedAudiobook, previous: AudiobookAttachmentEntity?) {
        rememberValidation(validationKey(prepared.attachment, prepared.edition), prepared.validated)
        // A player may still hold the previous media. Cold-process maintenance retires it.
    }

    private fun verifyIncomingTracks(
        archive: SecureArchive,
        manifest: AudiobookCueManifest,
        destinationRoot: File? = null
    ) {
        manifest.tracks.forEach { track ->
            val destination = destinationRoot?.let { root ->
                File(root, track.relativePath).canonicalFile.also {
                    require(it.toPath().startsWith(root.canonicalFile.toPath()))
                    it.parentFile?.mkdirs()
                }
            }
            val output = destination?.let(::FileOutputStream) ?: object : OutputStream() {
                override fun write(value: Int) = Unit
                override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
            }
            output.use {
                val digest = MessageDigest.getInstance("SHA-256")
                val count = archive.copyTo(track.relativePath, it, track.byteLength, digest)
                if (it is FileOutputStream) it.fd.sync()
                require(count == track.byteLength)
                require(digestHex(digest.digest()) == track.sha256)
            }
        }
    }

    suspend fun validatedForBook(bookId: String): ValidatedAudiobookAttachment? {
        val edition = dao.importedEditionForBook(bookId) ?: return null
        val entity = dao.audiobookAttachmentForEdition(edition.editionId) ?: return null
        val key = validationKey(entity, edition)
        synchronized(validationCache) { validationCache[key] }?.let { cached ->
            if (cached.isUnchangedInPrivateStorage(context.noBackupFilesDir)) return cached
            synchronized(validationCache) { validationCache.remove(key) }
        }
        return ValidatedAudiobookAttachment.fromPrivateStorage(
            entity, edition, context.noBackupFilesDir
        )?.also { rememberValidation(key, it) }
    }

    private fun validationKey(
        entity: AudiobookAttachmentEntity,
        edition: ImportedEditionEntity
    ) = ValidationKey(
        entity.audiobookId,
        entity.packageSha256,
        entity.manifestSha256,
        entity.manifestSchemaVersion,
        entity.storageRootPath,
        entity.totalDurationMs,
        entity.trackCount,
        entity.cueCount,
        edition.editionId,
        edition.canonicalSha256,
        edition.canonicalLength,
        edition.bookId
    )

    private fun rememberValidation(key: ValidationKey, value: ValidatedAudiobookAttachment) {
        synchronized(validationCache) {
            validationCache.clear()
            validationCache[key] = value
        }
    }

    private fun stage(uri: Uri): StagedPackage {
        stagingRoot.mkdirs()
        stagingRoot.listFiles()?.filter { clock() - it.lastModified() > STAGING_MAX_AGE_MS }?.forEach(File::delete)
        val destination = File(stagingRoot, "${UUID.randomUUID()}.storyaudio")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            openInput(uri)?.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total = Math.addExact(total, count.toLong())
                        if (total > MAX_PACKAGE_BYTES) throw ImportFailure.TooLarge()
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                    if (total < 1) throw ImportFailure.Malformed(MalformedStage.ARCHIVE_CONTENT)
                    output.fd.sync()
                }
            } ?: throw ImportFailure.Malformed(MalformedStage.ARCHIVE_CONTENT)
            return StagedPackage(destination, digestHex(digest.digest()))
        } catch (failure: Throwable) {
            destination.delete()
            throw failure
        }
    }

    private fun digestHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun writeAndSync(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { output -> output.write(bytes); output.fd.sync() }
    }

    private fun deleteOwnedTree(file: File) {
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return
        val root = runCatching { storageRoot.canonicalFile }.getOrNull() ?: return
        if (canonical == root || !canonical.toPath().startsWith(root.toPath())) return
        canonical.walkBottomUp().forEach(File::delete)
    }

    companion object {
        private const val MAX_PACKAGE_BYTES = 65L * 1024 * 1024 * 1024
        private const val STAGING_MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}
