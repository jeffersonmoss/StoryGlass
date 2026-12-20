package com.storyglass.narration.audiobook

import com.storyglass.narration.importer.Digests
import com.storyglass.narration.persistence.AudiobookAttachmentEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import java.io.File

class ValidatedAudiobookAttachment private constructor(
    val entity: AudiobookAttachmentEntity,
    val manifest: AudiobookCueManifest,
    val bookId: String,
    private val fileStamps: List<FileStamp>
) {
    private data class FileStamp(val path: String, val byteLength: Long, val modifiedAtMs: Long)

    fun isUnchangedInPrivateStorage(noBackupFilesDir: File): Boolean = runCatching {
        val privateRoot = noBackupFilesDir.canonicalFile
        val storageRoot = File(entity.storageRootPath).canonicalFile
        require(storageRoot != privateRoot && storageRoot.toPath().startsWith(privateRoot.toPath()))
        fileStamps.all { stamp ->
            val file = File(stamp.path)
            file.isFile && file.length() == stamp.byteLength && file.lastModified() == stamp.modifiedAtMs
        }
    }.getOrDefault(false)

    companion object {
        /**
         * Builds the cached result for a package whose manifest and media hashes were checked
         * while copying from the archive. Existing roots still use the full validator below.
         */
        internal fun fromVerifiedPrivateStorage(
            entity: AudiobookAttachmentEntity,
            edition: ImportedEditionEntity,
            noBackupFilesDir: File,
            manifest: AudiobookCueManifest,
            manifestBytes: ByteArray
        ): ValidatedAudiobookAttachment? = runCatching {
            require(entity.editionId == edition.editionId)
            require(entity.audiobookId == entity.packageSha256)
            require(AudiobookCueContract.isSupportedSchema(entity.manifestSchemaVersion))
            val privateRoot = noBackupFilesDir.canonicalFile
            val storageRoot = File(entity.storageRootPath).canonicalFile
            require(storageRoot != privateRoot && storageRoot.isDirectory &&
                storageRoot.toPath().startsWith(privateRoot.toPath()))
            val manifestFile = File(storageRoot, MANIFEST_NAME).canonicalFile
            require(manifestFile.parentFile == storageRoot && manifestFile.isFile)
            require(manifestFile.length() == manifestBytes.size.toLong())
            require(Digests.sha256(manifestFile) == entity.manifestSha256)
            require(entity.manifestSchemaVersion == manifest.schemaVersion)
            require(manifest.generationTiming?.sourceSha256?.let { it == edition.sourceSha256 } != false)
            require(manifest.editionId == edition.editionId &&
                manifest.canonicalSha256 == edition.canonicalSha256 &&
                manifest.canonicalLength == edition.canonicalLength)
            require(manifest.totalDurationMs == entity.totalDurationMs)
            require(manifest.tracks.size == entity.trackCount && manifest.cues.size == entity.cueCount)
            val stamps = mutableListOf(manifestFile.stamp())
            manifest.tracks.forEach { track ->
                val media = File(storageRoot, track.relativePath).canonicalFile
                require(media.toPath().startsWith(storageRoot.toPath()) && media.isFile)
                require(media.length() == track.byteLength)
                stamps += media.stamp()
            }
            ValidatedAudiobookAttachment(entity, manifest, edition.bookId, stamps)
        }.getOrNull()

        fun fromPrivateStorage(
            entity: AudiobookAttachmentEntity,
            edition: ImportedEditionEntity,
            noBackupFilesDir: File
        ): ValidatedAudiobookAttachment? = runCatching {
            require(entity.editionId == edition.editionId)
            require(entity.audiobookId == entity.packageSha256)
            require(AudiobookCueContract.isSupportedSchema(entity.manifestSchemaVersion))
            val privateRoot = noBackupFilesDir.canonicalFile
            val storageRoot = File(entity.storageRootPath).canonicalFile
            require(storageRoot != privateRoot && storageRoot.isDirectory &&
                storageRoot.toPath().startsWith(privateRoot.toPath()))
            val manifestFile = File(storageRoot, MANIFEST_NAME).canonicalFile
            require(manifestFile.parentFile == storageRoot && manifestFile.isFile)
            require(manifestFile.length() in 1..AudiobookCueContract.MAX_MANIFEST_BYTES.toLong())
            val manifestBytes = manifestFile.readBytes()
            require(Digests.sha256(manifestBytes) == entity.manifestSha256)
            val stamps = mutableListOf(manifestFile.stamp())
            val manifest = requireNotNull(AudiobookCueManifestCodec.decode(
                manifestBytes, edition.editionId, edition.canonicalSha256, edition.canonicalLength
            ))
            require(entity.manifestSchemaVersion == manifest.schemaVersion)
            require(manifest.generationTiming?.sourceSha256?.let { it == edition.sourceSha256 } != false)
            require(manifest.totalDurationMs == entity.totalDurationMs)
            require(manifest.tracks.size == entity.trackCount && manifest.cues.size == entity.cueCount)
            manifest.tracks.forEach { track ->
                val media = File(storageRoot, track.relativePath).canonicalFile
                require(media.toPath().startsWith(storageRoot.toPath()) && media.isFile)
                require(media.length() == track.byteLength && Digests.sha256(media) == track.sha256)
                stamps += media.stamp()
            }
            ValidatedAudiobookAttachment(entity, manifest, edition.bookId, stamps)
        }.getOrNull()

        private fun File.stamp() = FileStamp(absolutePath, length(), lastModified())

        const val MANIFEST_NAME = "manifest.json"
    }
}
