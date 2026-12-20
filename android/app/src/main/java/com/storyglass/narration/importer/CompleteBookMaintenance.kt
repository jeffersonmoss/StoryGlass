package com.storyglass.narration.importer

import android.content.Context
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.sync.withLock

/** Called once per process before prior players exist, never from a resumed reader or import completion. */
internal object CompleteBookMaintenance {
    suspend fun cleanOnColdStart(context: Context, dao: StoryGlassDao) = LibraryImportLock.mutex.withLock {
        val staging = File(context.noBackupFilesDir, "complete-book-staging")
        staging.listFiles().orEmpty().filter { it.name.startsWith("complete-book-") }.forEach { removeOwned(it, staging) }
        val audioRoot = File(context.noBackupFilesDir, "audiobooks")
        val references = dao.audiobookStorageRoots().map { File(it).canonicalPath }.toSet()
        // A missing/damaged database must never be interpreted as permission to purge a library.
        if (references.isEmpty()) return@withLock
        audioRoot.listFiles().orEmpty().filter { file ->
            (file.name.matches(Regex("[0-9a-f]{64}")) || file.name.endsWith(".partial")) &&
                file.canonicalPath !in references
        }.forEach { removeOwned(it, audioRoot) }
    }

    private fun removeOwned(file: File, root: File) {
        val normalized = file.toPath().toAbsolutePath().normalize()
        val boundary = root.toPath().toAbsolutePath().normalize()
        if (normalized == boundary || !normalized.startsWith(boundary)) return
        if (Files.isSymbolicLink(file.toPath())) { file.delete(); return }
        if (!file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) return
        file.listFiles()?.forEach { removeOwned(it, root) }
        file.delete()
    }
}
