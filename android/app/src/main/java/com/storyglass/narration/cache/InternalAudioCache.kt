package com.storyglass.narration.cache

import android.content.Context
import java.io.File
import java.security.MessageDigest

class InternalAudioCache(context: Context, private val ceilingBytes: Long = MAX_BYTES) {
    val directory = File(context.cacheDir, "synthetic-narration").apply { mkdirs() }
    val installedVoiceDirectory = File(context.noBackupFilesDir, "installed-voice-narration-cache").apply { mkdirs() }
    val importedDirectory = File(context.noBackupFilesDir, "imported-narration-cache").apply { mkdirs() }

    fun fileFor(index: Int) = File(directory, "segment-$index.wav")

    fun installedVoiceFileFor(
        contentVersion: String,
        contentIdentity: String,
        segmentIndex: Int,
        segmentStart: Int,
        segmentEndExclusive: Int,
        segmentText: String,
        voiceDigest: String
    ): File {
        require(contentVersion.isNotBlank() && contentIdentity.isNotBlank())
        require(segmentIndex >= 0 && segmentStart >= 0 && segmentEndExclusive == segmentStart + segmentText.length)
        require(voiceDigest.matches(Regex("[0-9a-f]{64}")))
        val textDigest = sha256(segmentText)
        val key = sha256(listOf(
            contentVersion, contentIdentity, segmentIndex.toString(), segmentStart.toString(),
            segmentEndExclusive.toString(), textDigest, voiceDigest
        ).joinToString("\n"))
        return File(installedVoiceDirectory, "$key.wav")
    }

    fun importedFileFor(digest: String, extension: String = "wav"): File {
        require(digest.matches(Regex("[0-9a-f]{64}")))
        require(extension.matches(Regex("[a-z0-9]{1,8}")))
        return File(importedDirectory, "$digest.$extension")
    }

    fun importedTemporaryFile(digest: String, generation: Long, extension: String = "wav"): File {
        require(digest.matches(Regex("[0-9a-f]{64}")))
        require(extension.matches(Regex("[a-z0-9]{1,8}")))
        return File(importedDirectory, ".$digest.$generation.$extension.partial")
    }

    fun trim() {
        val files = directory.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= ceilingBytes) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    fun trimImported(protectedFiles: Set<File> = emptySet()) {
        val files = importedDirectory.listFiles()?.filter { !it.name.startsWith(".") && it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= ceilingBytes) return
        // Sorting by a live stat() in the comparator causes hundreds of extra
        // filesystem operations, including for a queue that needs no eviction.
        val candidates = files.filterNot { it in protectedFiles }
            .map { it to it.lastModified() }.sortedBy { it.second }
        for ((file, _) in candidates) {
            if (total <= ceilingBytes) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    fun trimInstalled(protectedFiles: Set<File> = emptySet()) {
        val files = installedVoiceDirectory.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= ceilingBytes) break
            if (file in protectedFiles) continue
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    fun isInternal(context: Context): Boolean =
        directory.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator)

    fun isImportedPrivate(context: Context): Boolean =
        importedDirectory.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator)

    fun isInstalledVoicePrivate(context: Context): Boolean =
        installedVoiceDirectory.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator)

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object { const val MAX_BYTES = 64L * 1024L * 1024L }
}
