package com.storyglass.narration.bundle

import android.content.Context
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.persistence.StoryGlassDao
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class AskAvailabilityState { AVAILABLE, BOOK_ONLY, UNREADABLE, UNAVAILABLE }

data class AskAvailability(val state: AskAvailabilityState, val message: String) {
    val available: Boolean get() = state == AskAvailabilityState.AVAILABLE
    val foregroundAvailable: Boolean get() = state == AskAvailabilityState.AVAILABLE || state == AskAvailabilityState.BOOK_ONLY
}

class AskAvailabilityAuthority(
    private val context: Context,
    private val dao: StoryGlassDao,
    private val bundles: StoryBundleRepository = StoryBundleRepository(context, dao)
) {
    suspend fun fresh(bookId: String?): AskAvailability = withContext(Dispatchers.IO) {
        val book = bookId?.let { dao.book(it) } ?: return@withContext unavailable()
        if (!book.bookId.startsWith("imported:")) return@withContext AskAvailability(AskAvailabilityState.AVAILABLE, "Ask available")
        val edition = dao.importedEditionForBook(book.bookId) ?: return@withContext unreadable()
        val canonical = File(edition.canonicalTextPath)
        val privateRoot = context.noBackupFilesDir.toPath().normalize()
        if (!canonical.isFile || !canonical.toPath().normalize().startsWith(privateRoot)) return@withContext unreadable()
        val bytes = runCatching { canonical.readBytes() }.getOrNull() ?: return@withContext unreadable()
        if (Digests.sha256(bytes) != edition.canonicalSha256 || bytes.toString(Charsets.UTF_8).length != edition.canonicalLength) return@withContext unreadable()
        if (bundles.validatedContext(book.bookId) != null) {
            AskAvailability(AskAvailabilityState.AVAILABLE, "Ask available")
        } else {
            AskAvailability(AskAvailabilityState.BOOK_ONLY, "Ask available using book text through your current location")
        }
    }

    private fun unreadable() = AskAvailability(AskAvailabilityState.UNREADABLE, "Ask unavailable")
    private fun unavailable() = AskAvailability(AskAvailabilityState.UNAVAILABLE, "Ask unavailable")
}
