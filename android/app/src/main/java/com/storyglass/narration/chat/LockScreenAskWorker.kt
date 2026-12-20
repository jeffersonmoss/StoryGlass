package com.storyglass.narration.chat

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.storyglass.narration.bundle.AskAvailabilityAuthority
import com.storyglass.narration.bundle.BuildVariantTrustedSignerCatalog
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.models.ModelRegistry
import com.storyglass.narration.persistence.ReaderStateEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import com.storyglass.narration.providers.ProviderPipelineException
import com.storyglass.narration.settings.LockScreenAskConsentStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

open class LockScreenAskWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    protected open fun runtime(): LockScreenAskRuntime = DisabledLockScreenAskRuntime.value

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(LockScreenAskScheduler.INPUT_JOB_ID) ?: return Result.success()
        if (!jobId.matches(Regex("[0-9a-f]{32}")) || inputData.keyValueMap.size != 1) return Result.success()
        return try {
            execute(jobId)
        } catch (_: CancellationException) {
            withContext(NonCancellable) { settleCancellation(jobId) }
            Result.success()
        }
    }

    private suspend fun execute(jobId: String): Result {
        val store = PendingAskStore(applicationContext)
        val dao = StoryGlassDatabase.get(applicationContext).storyGlassDao()
        if (dao.lockScreenAskReceipt(jobId) != null) { store.delete(jobId); return Result.success() }
        val envelope = store.load(jobId) ?: return Result.success()
        if (envelope.state == PendingAskState.DISPATCHING) {
            store.transition(jobId, PendingAskState.DISPATCHING, PendingAskState.INDETERMINATE)
            return Result.success()
        }
        if (envelope.state != PendingAskState.READY) return Result.success()
        if (System.currentTimeMillis() - envelope.createdAtEpochMs > LockScreenAskRetention.READY_MS) {
            store.transition(jobId, PendingAskState.READY, PendingAskState.FINAL_FAILURE); return Result.success()
        }
        val preferences = ChatPreferences(applicationContext)
        val runtime = runtime()
        if ((!LockScreenAskActivation.OPENROUTER_ENABLED && !runtime.generatedFake) || LockScreenAskActivation.GEMINI_ENABLED) return finalFailure(store, jobId)
        if (!preferences.lockScreen().textEnabled || !LockScreenAskConsentStore(applicationContext).accepted()) return finalFailure(store, jobId)
        if (preferences.selectedModelId() != envelope.modelStableId || preferences.spoilerMode() != envelope.spoilerMode) return finalFailure(store, jobId)
        val reader = dao.readerState()
        if (reader?.route != ReaderStateEntity.READER || reader.activeBookId != envelope.bookId) return finalFailure(store, jobId)
        val book = dao.book(envelope.bookId) ?: return finalFailure(store, jobId)
        val model = ModelRegistry(applicationContext).all().firstOrNull { it.id == envelope.modelStableId } ?: return finalFailure(store, jobId)
        if (model.provider != com.storyglass.narration.providers.Provider.OPENROUTER) return finalFailure(store, jobId)
        val bundles = StoryBundleRepository(applicationContext, dao, BuildVariantTrustedSignerCatalog)
        val availability = AskAvailabilityAuthority(applicationContext, dao, bundles)
        if (!availability.fresh(book.bookId).available) return finalFailure(store, jobId)
        val mapper = if (book.bookId.startsWith("imported:")) bundles.validatedContext(book.bookId)?.boundaryMapper ?: return finalFailure(store, jobId)
            else SyntheticEdition.boundaryMapper
        val currentOffset = book.currentCanonicalOffset.coerceIn(0, book.canonicalLength)
        val currentBoundary = mapper.revealSequenceAt(currentOffset)
        val dispatchOffset = if (envelope.spoilerMode == SpoilerMode.OFF && currentBoundary >= envelope.capturedRevealSequence)
            envelope.canonicalOffset.coerceAtMost(currentOffset) else currentOffset
        if (envelope.spoilerMode == SpoilerMode.OFF && mapper.revealSequenceAt(dispatchOffset) > minOf(currentBoundary, envelope.capturedRevealSequence)) return finalFailure(store, jobId)
        store.transition(jobId, PendingAskState.READY, PendingAskState.DISPATCHING) ?: return Result.success()
        return try {
            val repository = ChatRepository(dao, transportRouter = runtime.transports,
                authenticatedContext = bundles::validatedContext, askAvailability = availability::fresh)
            val result = repository.ask(ConversationKey(book.bookId, model.id, envelope.spoilerMode), dispatchOffset, model,
                envelope.prompt, successReceiptJobId = jobId)
            store.transition(jobId, PendingAskState.DISPATCHING, PendingAskState.SUCCEEDED)
            store.delete(jobId)
            if (preferences.lockScreen().textEnabled) ChatNotifications.show(applicationContext,
                result.turns.lastOrNull { it.role == "ASSISTANT" }?.normalizedText?.let(::NormalizedAnswer))
            Result.success()
        } catch (_: ProviderPipelineException) {
            store.transition(jobId, PendingAskState.DISPATCHING, PendingAskState.FINAL_FAILURE)
            Result.success()
        } catch (_: SecurityException) {
            store.transition(jobId, PendingAskState.DISPATCHING, PendingAskState.FINAL_FAILURE)
            Result.success()
        }
    }

    private fun finalFailure(store: PendingAskStore, jobId: String): Result {
        store.transition(jobId, PendingAskState.READY, PendingAskState.FINAL_FAILURE)
        return Result.success()
    }

    private suspend fun settleCancellation(jobId: String) {
        val store = PendingAskStore(applicationContext)
        val dao = StoryGlassDatabase.get(applicationContext).storyGlassDao()
        if (dao.lockScreenAskReceipt(jobId) != null) {
            store.delete(jobId)
            return
        }
        settleState(store, jobId)
    }

    private fun settleState(store: PendingAskStore, jobId: String) {
        when (store.load(jobId)?.state) {
            PendingAskState.READY -> {
                store.transition(jobId, PendingAskState.READY, PendingAskState.CANCELLED)
                store.delete(jobId)
            }
            PendingAskState.DISPATCHING ->
                store.transition(jobId, PendingAskState.DISPATCHING, PendingAskState.INDETERMINATE)
            else -> Unit
        }
    }
}
