package com.storyglass.narration.diagnostics

import android.content.Context
import com.storyglass.narration.chat.ChatPreferences
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class RuntimeDiagnostics(private val context: Context, private val preferences: ChatPreferences = ChatPreferences(context)) {
    private val directory = File(context.noBackupFilesDir, "runtime-diagnostics")
    private val file = File(directory, "events.txt")

    @Synchronized fun record(outcome: String, failureKind: String? = null) {
        if (!preferences.runtimeDiagnosticsEnabled()) return
        require(outcome in setOf("success", "failure"))
        require(failureKind == null || failureKind in ALLOWED_FAILURES)
        directory.mkdirs()
        val line = listOf(System.currentTimeMillis().toString(), outcome, failureKind ?: "none").joinToString("|")
        val lines = (if (file.isFile) file.readLines() else emptyList()).takeLast(MAX_RECORDS - 1) + line
        var retained = lines
        while ((retained.joinToString("\n") + "\n").toByteArray().size > MAX_BYTES) retained = retained.drop(1)
        val partial = File(directory, ".events.partial")
        partial.writeText(retained.joinToString("\n", postfix = "\n"))
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized fun clear() { file.delete(); directory.listFiles()?.forEach { it.delete() } }
    fun eventCount(): Int = if (file.isFile) file.readLines().size else 0
    fun isPrivate(): Boolean = file.toPath().normalize().startsWith(context.noBackupFilesDir.toPath().normalize())

    companion object {
        const val MAX_RECORDS = 100
        const val MAX_BYTES = 32_768
        private val ALLOWED_FAILURES = setOf(
            "UNAVAILABLE", "AUTHENTICATION", "RATE_LIMITED", "REJECTED", "SERVER", "TIMEOUT",
            "TOO_LARGE", "CONTEXT_TOO_LARGE", "INVALID_RESPONSE", "INCOMPLETE", "STALE", "CANCELLED"
        )
    }
}
