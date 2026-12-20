package com.storyglass.narration.voice.cloud

import android.content.Context
import java.io.File
import java.security.MessageDigest

class GeminiNarrationConsentStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "gemini-narration-consent").apply { mkdirs() }
    private val global = File(directory, "global-v${GeminiNarrationContract.CONSENT_VERSION}")
    fun grantGlobal() { global.writeText("accepted") }
    fun confirmBook(bookId: String) { require(global()); File(directory, "book-${digest(bookId)}").writeText("accepted") }
    fun allowed(bookId: String) = global() && File(directory, "book-${digest(bookId)}").isFile
    fun global() = global.readTextOrNull() == "accepted"
    fun revoke(cache: CloudNarrationCache) { directory.listFiles()?.forEach { it.delete() }; cache.clear() }
    fun isPrivate(context: Context) = directory.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator)
    private fun File.readTextOrNull() = runCatching { readText() }.getOrNull()
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
