package com.storyglass.narration.chat

import com.storyglass.narration.bundle.ValidatedEditionContext
import com.storyglass.narration.bundle.AskAvailability
import com.storyglass.narration.bundle.AskAvailabilityState
import com.storyglass.narration.models.ModelDefinition
import com.storyglass.narration.persistence.ChatConversationEntity
import com.storyglass.narration.persistence.ChatTurnEntity
import com.storyglass.narration.persistence.ChatUsageEntity
import com.storyglass.narration.persistence.StoryGlassDao
import com.storyglass.narration.providers.ChatTransportRouter
import com.storyglass.narration.providers.NormalizedUsage
import com.storyglass.narration.providers.ProviderFailureKind
import com.storyglass.narration.providers.ProviderPipeline
import com.storyglass.narration.providers.ProviderPipelineException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import com.storyglass.narration.diagnostics.RuntimeDiagnostics

data class ConversationKey(val bookId: String, val modelStableId: String, val spoilerMode: SpoilerMode)
data class ChatResult(val turns: List<ChatTurnEntity>, val usage: NormalizedUsage)

class ChatRepository(
    private val dao: StoryGlassDao,
    private val boundaryMapper: BoundaryMapper = SyntheticEdition.boundaryMapper,
    private val gate: SpoilerGate = SpoilerGate(SyntheticEdition.facts),
    private val transportRouter: ChatTransportRouter = ChatTransportRouter(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val authenticatedContext: suspend (String) -> ValidatedEditionContext? = { null },
    private val askAvailability: suspend (String) -> AskAvailability = { bookId ->
        if (bookId.startsWith("imported:")) AskAvailability(AskAvailabilityState.BOOK_ONLY, "Ask available using book text through your current location")
        else AskAvailability(AskAvailabilityState.AVAILABLE, "Ask available")
    },
    private val bookText: suspend (String) -> BookTextSnapshot? = { null },
    private val diagnostics: RuntimeDiagnostics? = null
) {
    suspend fun transcript(key: ConversationKey, canonicalOffset: Int): List<ChatTurnEntity> {
        val context = contextFor(key.bookId, canonicalOffset)
        val conversation = prepare(key, context)
        return dao.chatTurns(conversation.conversationId)
    }

    suspend fun ask(
        key: ConversationKey,
        canonicalOffset: Int,
        model: ModelDefinition,
        question: String,
        readerContext: ReaderPromptContext? = null,
        acceptResult: () -> Boolean = { true },
        successReceiptJobId: String? = null
    ): ChatResult {
        require(model.id == key.modelStableId) { "Conversation model mismatch" }
        val context = contextFor(key.bookId, canonicalOffset, enforceAvailability = true)
        val conversation = prepare(key, context)
        val prompt = TextNormalizer.prompt(question)
        val history = completeHistory(dao.recentChatTurns(conversation.conversationId, SpoilerGate.MAX_EXCHANGES * 2))
        val providerPrompt = readerContext?.let { reader ->
            if (context.bookSource == null) ReaderContextPrefix.attach(reader, context.boundary, prompt)
            else ReaderContextPrefix.attachBookOnly(
                reader.copy(
                    canonicalOffset = context.bookSource.canonicalEndExclusive,
                    canonicalLength = context.bookSource.canonicalLength
                ),
                prompt
            )
        } ?: prompt
        val safeRequest = context.gate.build(providerPrompt, history, key.spoilerMode, context.boundary)
        val response = try {
            context.bookSource?.let { ProviderPipeline.execute(safeRequest, model, transportRouter, it) }
                ?: ProviderPipeline.execute(safeRequest, model, transportRouter)
        } catch (failure: ProviderPipelineException) {
            runCatching { diagnostics?.record("failure", failure.kind.name) }
            throw failure
        }
        if (!acceptResult()) throw ProviderPipelineException(ProviderFailureKind.STALE)
        val now = clock()
        val userTurn = ChatTurnEntity(conversationId = conversation.conversationId, role = "USER", normalizedText = prompt.text,
                createdAtEpochMs = now, syntheticInputTokens = null, syntheticOutputTokens = null, finishState = null)
        val assistantTurn = ChatTurnEntity(conversationId = conversation.conversationId, role = "ASSISTANT", normalizedText = response.answer.text,
                createdAtEpochMs = now + 1, syntheticInputTokens = null, syntheticOutputTokens = null, finishState = "COMPLETE")
        val usage = ChatUsageEntity(0, conversation.conversationId, response.usage.provider.name, response.usage.inputTokens,
                response.usage.outputTokens, response.usage.costDecimal, response.usage.costProvenance.name,
                response.usage.pricingVersion, now + 1)
        if (successReceiptJobId == null) dao.appendCompleteExchange(userTurn, assistantTurn, usage)
        else dao.appendCompleteExchangeWithReceipt(userTurn, assistantTurn, usage, successReceiptJobId)
        // A diagnostics write failure must never offer a paid retry for a committed answer.
        runCatching { diagnostics?.record("success") }
        return ChatResult(dao.chatTurns(conversation.conversationId), response.usage)
    }

    suspend fun newChat(key: ConversationKey, canonicalOffset: Int) {
        val context = contextFor(key.bookId, canonicalOffset)
        val conversation = prepare(key, context)
        dao.deleteChatTurns(conversation.conversationId)
    }

    private suspend fun prepare(key: ConversationKey, context: ResolvedAskContext): ChatConversationEntity {
        val now = clock()
        val storageMode = if (context.bookSource == null) key.spoilerMode.name else "${key.spoilerMode.name}:BOOK_PREFIX"
        return dao.prepareChatConversation(
            ChatConversationEntity(
                conversationId = UUID.randomUUID().toString(), bookId = key.bookId,
                modelStableId = key.modelStableId, spoilerMode = storageMode,
                lastBoundarySeq = if (key.spoilerMode == SpoilerMode.OFF || context.bookSource != null) context.boundary else null,
                createdAtEpochMs = now, updatedAtEpochMs = now
            ),
            context.boundary,
            resetAllModesOnBackward = context.bookSource != null
        )
    }

    private suspend fun contextFor(
        bookId: String,
        canonicalOffset: Int,
        enforceAvailability: Boolean = false
    ): ResolvedAskContext {
        if (!bookId.startsWith("imported:")) {
            if (enforceAvailability && !askAvailability(bookId).foregroundAvailable) {
                throw SecurityException("Ask unavailable")
            }
            return ResolvedAskContext(boundaryMapper.revealSequenceAt(canonicalOffset), gate, null)
        }
        val availability = askAvailability(bookId)
        if (enforceAvailability && !availability.foregroundAvailable) throw SecurityException("Ask unavailable")
        if (!availability.foregroundAvailable) throw SecurityException("Ask unavailable")
        if (availability.state == AskAvailabilityState.BOOK_ONLY) {
            val snapshot = bookText(bookId) ?: throw SecurityException("Verified canonical book text required")
            val book = dao.book(bookId) ?: throw SecurityException("Book unavailable")
            if (bookId != "imported:${snapshot.editionId}" || snapshot.canonicalText.length != book.canonicalLength) {
                throw SecurityException("Canonical edition identity mismatch")
            }
            val source = BookOnlySourceContext.from(snapshot.title, snapshot.canonicalText, canonicalOffset)
            return ResolvedAskContext(source.canonicalEndExclusive, SpoilerGate(emptyList()), source)
        }
        val routed = authenticatedContext(bookId) ?: throw SecurityException("Authenticated Story Bundle required")
        return ResolvedAskContext(
            routed.boundaryMapper.revealSequenceAt(canonicalOffset),
            SpoilerGate(routed.facts),
            null
        )
    }

    private data class ResolvedAskContext(
        val boundary: Int,
        val gate: SpoilerGate,
        val bookSource: BookOnlySourceContext?
    ) {
        init {
            require(boundary >= 0)
        }
    }

    private fun completeHistory(rowsNewestFirst: List<ChatTurnEntity>): List<NormalizedExchange> {
        val rows = rowsNewestFirst.reversed()
        return rows.chunked(2).mapNotNull { pair ->
            if (pair.size == 2 && pair[0].role == "USER" && pair[1].role == "ASSISTANT") {
                NormalizedExchange(NormalizedPrompt(pair[0].normalizedText), NormalizedAnswer(pair[1].normalizedText))
            } else null
        }.takeLast(SpoilerGate.MAX_EXCHANGES)
    }
}

class ChatCoordinator(private val repository: ChatRepository) {
    private val generation = AtomicLong()

    suspend fun transcript(key: ConversationKey, canonicalOffset: Int) = repository.transcript(key, canonicalOffset)

    suspend fun ask(
        key: ConversationKey,
        canonicalOffset: Int,
        model: ModelDefinition,
        question: String,
        readerContext: ReaderPromptContext? = null
    ): ChatResult {
        val token = generation.incrementAndGet()
        return repository.ask(key, canonicalOffset, model, question, readerContext, acceptResult = { generation.get() == token })
    }

    suspend fun resubmit(key: ConversationKey, canonicalOffset: Int, model: ModelDefinition, retainedQuestion: String,
                      confirmation: String, notBeforeEpochMs: Long = 0L,
                      readerContext: ReaderPromptContext? = null): ChatResult {
        require(confirmation == RetryChargeWarning.TEXT) { "Explicit retry confirmation required" }
        require(System.currentTimeMillis() >= notBeforeEpochMs) { "Retry is not available yet" }
        val token = generation.incrementAndGet()
        return repository.ask(
            key, canonicalOffset, model, retainedQuestion, readerContext, acceptResult = { generation.get() == token }
        )
    }

    suspend fun newChat(key: ConversationKey, canonicalOffset: Int) {
        generation.incrementAndGet()
        repository.newChat(key, canonicalOffset)
    }

    fun cancel() {
        generation.incrementAndGet()
    }
}
