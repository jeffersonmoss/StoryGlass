package com.storyglass.narration.chat

import android.content.Context
import com.storyglass.narration.bundle.BuildVariantTrustedSignerCatalog
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.models.ModelRegistry
import com.storyglass.narration.persistence.ReaderStateEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import java.util.UUID

class LockScreenAskCapture(private val context: Context) {
    suspend fun capture(rawPrompt: String, now: Long = System.currentTimeMillis()): PendingAskEnvelope? {
        val prompt = runCatching { TextNormalizer.prompt(rawPrompt) }.getOrNull() ?: return null
        val preferences = ChatPreferences(context)
        if (!preferences.lockScreen().textEnabled) return null
        val dao = StoryGlassDatabase.get(context).storyGlassDao()
        val state = dao.readerState() ?: return null
        if (state.route != ReaderStateEntity.READER) return null
        val book = state.activeBookId?.let { dao.book(it) } ?: return null
        val model = ModelRegistry(context).all().firstOrNull { it.id == preferences.selectedModelId() } ?: return null
        val mapper = if (book.bookId.startsWith("imported:")) {
            StoryBundleRepository(context, dao, BuildVariantTrustedSignerCatalog).validatedContext(book.bookId)?.boundaryMapper ?: return null
        } else SyntheticEdition.boundaryMapper
        val offset = book.currentCanonicalOffset.coerceIn(0, book.canonicalLength)
        return PendingAskEnvelope(UUID.randomUUID().toString().replace("-", ""), prompt.text, book.bookId, model.id,
            preferences.spoilerMode(), mapper.revealSequenceAt(offset), offset, now, PendingAskState.READY)
    }
}
