package com.storyglass.narration.voice.cloud

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class CloudNarrationCache(context: Context, private val ceilingBytes: Long = MAX_BYTES) {
    val directory = File(context.noBackupFilesDir, "gemini-narration-cache").apply { mkdirs() }
    fun fileFor(digest: String): File { require(digest.matches(Regex("[0-9a-f]{64}"))); return File(directory, "$digest.pcm") }
    fun get(digest: String): File? = fileFor(digest).takeIf { it.isFile && it.length() > 0 }?.also { it.setLastModified(System.currentTimeMillis()) }
    fun publish(digest: String, bytes: ByteArray): File {
        val ready = fileFor(digest); val partial = File(directory, ".$digest.partial")
        partial.writeBytes(bytes)
        Files.move(partial.toPath(), ready.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return ready
    }
    fun trim(active: Set<File> = emptySet()) {
        val files = directory.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        files.forEach { if (total > ceilingBytes && it !in active) { val size = it.length(); if (it.delete()) total -= size } }
    }
    fun clear() { directory.listFiles()?.forEach { it.delete() } }
    fun isPrivate(context: Context) = directory.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator)
    companion object { const val MAX_BYTES = 64L * 1024L * 1024L }
}
