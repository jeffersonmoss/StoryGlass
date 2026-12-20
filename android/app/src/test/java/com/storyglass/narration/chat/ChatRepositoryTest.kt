package com.storyglass.narration.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.bundle.AskAvailability
import com.storyglass.narration.bundle.AskAvailabilityState
import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.ChatConversationEntity
import com.storyglass.narration.persistence.ChatTurnEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import com.storyglass.narration.providers.ChatTransportRouter
import com.storyglass.narration.providers.Provider
import com.storyglass.narration.providers.ProviderPipelineException
import com.storyglass.narration.providers.ProviderWireResponse
import com.storyglass.narration.providers.ScriptedFakeChatTransport
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatRepositoryTest {
    private lateinit var db: StoryGlassDatabase

    @Before fun setup() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
            db.storyGlassDao().insertBook(BookEntity("book-a", "Synthetic volume", 300, 0, 1, "chat-test"))
            db.storyGlassDao().insertBook(BookEntity("book-b", "Synthetic volume two", 300, 0, 1, "chat-test"))
        }
    }

    @After fun close() { db.close() }

    @Test fun transcriptsSeparateRestoreResetAndBackwardClearBeforeDisplay() = runBlocking {
        val transport = ScriptedFakeChatTransport(List(8) { completeResponse() })
        val repository = ChatRepository(db.storyGlassDao(), transportRouter = router(transport), clock = { 100L })
        val offA = ConversationKey("book-a", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        val onA = offA.copy(spoilerMode = SpoilerMode.ON)
        val alternate = BuiltInModels.OPENROUTER.copy(id = "compatible-second-model")
        val otherModel = offA.copy(modelStableId = alternate.id)
        val otherBook = offA.copy(bookId = "book-b")
        repository.ask(offA, 200, BuiltInModels.OPENROUTER, "first")
        repository.ask(onA, 200, BuiltInModels.OPENROUTER, "second")
        repository.ask(otherModel, 200, alternate, "third")
        repository.ask(otherBook, 200, BuiltInModels.OPENROUTER, "fourth")
        assertEquals(2, repository.transcript(offA, 200).size)
        assertEquals(2, repository.transcript(onA, 200).size)
        assertEquals(2, repository.transcript(otherModel, 200).size)
        assertEquals(2, repository.transcript(otherBook, 200).size)
        assertTrue(repository.transcript(offA, 0).isEmpty())
        assertTrue(repository.transcript(otherModel, 0).isEmpty())
        assertEquals(2, repository.transcript(onA, 0).size)
        repository.newChat(onA, 0)
        assertTrue(repository.transcript(onA, 0).isEmpty())
    }

    @Test fun repositorySendsBoundedHistoryAndPersistsCompleteTurnWithUsageAtomically() = runBlocking {
        val transport = ScriptedFakeChatTransport(List(8) { completeResponse() })
        val repository = ChatRepository(db.storyGlassDao(), transportRouter = router(transport))
        val key = ConversationKey("book-a", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        (1..8).forEach { repository.ask(key, 0, BuiltInModels.OPENROUTER, "question $it") }
        assertEquals(6, transport.lastRequest!!.history.size)
        assertEquals("question 2", transport.lastRequest!!.history.first().prompt)
        val persisted = repository.transcript(key, 0)
        assertEquals(16, persisted.size)
        val assistant = persisted.last()
        val usage = db.storyGlassDao().chatUsage(assistant.turnRowId)
        assertEquals("OPENROUTER", usage!!.provider)
        assertEquals("0.00125", usage.costDecimal)
        assertTrue(persisted.all { !it.normalizedText.contains("Diagnostics") && !it.normalizedText.contains("entry_id") })
    }

    @Test fun incompleteAndStaleResponsesPersistNoTurnOrUsageAndNeverRetry() = runBlocking {
        val incomplete = ScriptedFakeChatTransport(listOf(ProviderWireResponse(200,
            """{"choices":[{"finish_reason":"length","message":{"content":"partial"}}],"usage":{"prompt_tokens":1,"completion_tokens":1,"cost":"0.1"}}""")))
        val repository = ChatRepository(db.storyGlassDao(), transportRouter = router(incomplete))
        val key = ConversationKey("book-a", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        assertTrue(runCatching { repository.ask(key, 0, BuiltInModels.OPENROUTER, "question") }.exceptionOrNull() is ProviderPipelineException)
        assertEquals(1, incomplete.callCount)
        assertTrue(repository.transcript(key, 0).isEmpty())

        val stale = ScriptedFakeChatTransport(listOf(completeResponse()))
        val staleRepository = ChatRepository(db.storyGlassDao(), transportRouter = router(stale))
        assertTrue(runCatching { staleRepository.ask(key, 0, BuiltInModels.OPENROUTER, "question", acceptResult = { false }) }.exceptionOrNull() is ProviderPipelineException)
        assertTrue(staleRepository.transcript(key, 0).isEmpty())
        assertNull(db.storyGlassDao().chatUsage(1_000_000))
    }

    @Test fun importedEditionCannotFallBackToSyntheticContext() = runBlocking {
        db.storyGlassDao().insertBook(BookEntity("imported:${"a".repeat(64)}", "Generated import", 30, 0, 1, "generated-fixture-import-v1"))
        val repository = ChatRepository(db.storyGlassDao())
        val key = ConversationKey("imported:${"a".repeat(64)}", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        assertTrue(runCatching { repository.transcript(key, 0) }.exceptionOrNull() is SecurityException)
    }

    @Test fun unavailableAskStopsBeforeTransportAndPersistsNothing() = runBlocking {
        val transport = ScriptedFakeChatTransport(listOf(completeResponse()))
        val repository = ChatRepository(db.storyGlassDao(), transportRouter = router(transport),
            askAvailability = { AskAvailability(AskAvailabilityState.UNAVAILABLE, "Ask unavailable") })
        val key = ConversationKey("book-a", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        assertTrue(runCatching { repository.ask(key, 0, BuiltInModels.OPENROUTER, "question") }.exceptionOrNull() is SecurityException)
        assertEquals(0, transport.callCount)
        assertTrue(repository.transcript(key, 0).isEmpty())
    }

    @Test fun readerContextReachesProviderButOnlyVisibleQuestionPersists() = runBlocking {
        val transport = ScriptedFakeChatTransport(listOf(completeResponse()))
        val repository = ChatRepository(db.storyGlassDao(), transportRouter = router(transport))
        val key = ConversationKey("book-a", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        val context = ReaderPromptContext(
            bookTitle = "Synthetic volume",
            chapterLabel = "Chapter 2 · The Courtyard",
            canonicalOffset = 75,
            canonicalLength = 300,
            excerpt = "The paper kite crosses the courtyard."
        )

        repository.ask(key, 75, BuiltInModels.OPENROUTER, "What does that mean?", context)

        val providerPrompt = requireNotNull(transport.lastRequest).prompt
        assertTrue(providerPrompt.contains(ReaderContextPrefix.VERSION))
        assertTrue(providerPrompt.contains("chapter_json=\"Chapter 2 · The Courtyard\""))
        assertTrue(providerPrompt.contains("spoiler_ceiling_sequence=2"))
        assertTrue(providerPrompt.endsWith("USER_QUESTION:\nWhat does that mean?"))
        val persisted = repository.transcript(key, 75)
        assertEquals("What does that mean?", persisted.first { it.role == "USER" }.normalizedText)
        assertFalse(persisted.any { it.normalizedText.contains(ReaderContextPrefix.VERSION) })
        assertFalse(persisted.any { it.normalizedText.contains(context.excerpt) })
    }

    @Test fun bookOnlyAskSendsExactAlreadyReadPrefixAndPersistsNeitherSourceNorLocationEnvelope() = runBlocking {
        val text = "Opening words. Seen material 😀 FUTURE SECRET"
        val end = text.indexOf(" FUTURE")
        val editionId = "c".repeat(64)
        val bookId = "imported:$editionId"
        val dao = db.storyGlassDao()
        dao.insertBook(BookEntity(bookId, "Imported volume", text.length, end, 4, "imported"))
        val before = requireNotNull(dao.book(bookId))
        val transport = ScriptedFakeChatTransport(listOf(completeResponse()))
        val repository = bookOnlyRepository(bookId, editionId, text, transport)
        val key = ConversationKey(bookId, BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        val reader = ReaderPromptContext("Imported volume", "Chapter 1", end, text.length, "Seen material 😀")

        repository.ask(key, end, BuiltInModels.OPENROUTER, "Who is present?", reader)

        val request = requireNotNull(transport.lastRequest)
        val source = requireNotNull(request.sourceContext)
        assertTrue(source.contains("Opening words. Seen material 😀"))
        assertFalse(source.contains("FUTURE"))
        assertTrue(request.prompt.contains("knowledge_ceiling=canonical_book_text_prefix"))
        val persisted = repository.transcript(key, end)
        assertEquals("Who is present?", persisted.first { it.role == "USER" }.normalizedText)
        assertFalse(persisted.any { it.normalizedText.contains("Opening words") })
        assertTrue(dao.chatConversation(bookId, BuiltInModels.OPENROUTER.id, "OFF:BOOK_PREFIX") != null)
        assertNull(dao.chatConversation(bookId, BuiltInModels.OPENROUTER.id, "OFF"))
        assertEquals(before, dao.book(bookId))
    }

    @Test fun bookOnlyOverflowFailsBeforeTransportAndPersistsNoExchange() = runBlocking {
        val text = "a".repeat(3_100_000)
        val editionId = "d".repeat(64)
        val bookId = "imported:$editionId"
        db.storyGlassDao().insertBook(BookEntity(bookId, "Large import", text.length, text.length, 5, "imported"))
        val transport = ScriptedFakeChatTransport(listOf(completeResponse()))
        val repository = bookOnlyRepository(bookId, editionId, text, transport)
        val key = ConversationKey(bookId, BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)

        val failure = runCatching {
            repository.ask(key, text.length, BuiltInModels.OPENROUTER, "Summarize what I have read")
        }.exceptionOrNull() as ProviderPipelineException

        assertEquals(com.storyglass.narration.providers.ProviderFailureKind.CONTEXT_TOO_LARGE, failure.kind)
        assertEquals(0, transport.callCount)
        assertTrue(repository.transcript(key, text.length).isEmpty())
    }

    @Test fun bookOnlyRewindClearsBothSpoilerModesWhileForwardAndEqualPositionsPreserveHistory() = runBlocking {
        val text = (1..80).joinToString(" ") { "word$it" }
        val editionId = "e".repeat(64)
        val bookId = "imported:$editionId"
        db.storyGlassDao().insertBook(BookEntity(bookId, "Imported volume", text.length, 0, 6, "imported"))
        val transport = ScriptedFakeChatTransport(List(4) { completeResponse() })
        val repository = bookOnlyRepository(bookId, editionId, text, transport)
        val off = ConversationKey(bookId, BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
        val on = off.copy(spoilerMode = SpoilerMode.ON)

        repository.ask(off, 300, BuiltInModels.OPENROUTER, "off later")
        repository.ask(on, 300, BuiltInModels.OPENROUTER, "on later")
        assertEquals(2, repository.transcript(off, 300).size)
        assertEquals(2, repository.transcript(on, 300).size)

        assertTrue(repository.transcript(off, 100).isEmpty())
        assertTrue(repository.transcript(on, 100).isEmpty())
        repository.ask(on, 100, BuiltInModels.OPENROUTER, "on earlier")
        assertEquals(2, repository.transcript(on, 100).size)
        assertEquals(2, repository.transcript(on, 100).size)
        assertEquals(2, repository.transcript(on, 150).size)
    }

    @Test fun bookOnlyRewindPreservesAuthenticatedBibleConversation() = runBlocking {
        val dao = db.storyGlassDao()
        val modelId = BuiltInModels.OPENROUTER.id
        val bible = ChatConversationEntity("bible", "book-a", modelId, "OFF", 500, 1, 1)
        val bookOff = ChatConversationEntity("book-off", "book-a", modelId, "OFF:BOOK_PREFIX", 300, 1, 1)
        val bookOn = ChatConversationEntity("book-on", "book-a", modelId, "ON:BOOK_PREFIX", 300, 1, 1)
        listOf(bible, bookOff, bookOn).forEach { conversation ->
            dao.insertChatConversation(conversation)
            dao.insertChatTurn(ChatTurnEntity(
                conversationId = conversation.conversationId,
                role = "USER",
                normalizedText = "retained-or-cleared",
                createdAtEpochMs = 1,
                syntheticInputTokens = null,
                syntheticOutputTokens = null,
                finishState = null
            ))
        }

        dao.prepareChatConversation(bookOff.copy(updatedAtEpochMs = 2), 100, resetAllModesOnBackward = true)

        assertEquals(1, dao.recentChatTurns(bible.conversationId, 10).size)
        assertEquals(500, dao.chatConversation("book-a", modelId, "OFF")!!.lastBoundarySeq)
        assertTrue(dao.recentChatTurns(bookOff.conversationId, 10).isEmpty())
        assertTrue(dao.recentChatTurns(bookOn.conversationId, 10).isEmpty())
    }

    private fun bookOnlyRepository(
        bookId: String,
        editionId: String,
        text: String,
        transport: ScriptedFakeChatTransport
    ) = ChatRepository(
        db.storyGlassDao(),
        transportRouter = router(transport),
        askAvailability = { requested ->
            assertEquals(bookId, requested)
            AskAvailability(AskAvailabilityState.BOOK_ONLY, "Ask available using book text")
        },
        bookText = { requested ->
            assertEquals(bookId, requested)
            BookTextSnapshot("Imported volume", editionId, "f".repeat(64), text)
        }
    )

    private fun router(transport: ScriptedFakeChatTransport) = ChatTransportRouter(mapOf(Provider.OPENROUTER to transport))

    private fun completeResponse() = ProviderWireResponse(200,
        """{"choices":[{"finish_reason":"stop","message":{"content":"Direct answer: normalized reply\nDiagnostics:\nentry_id=hidden"}}],"usage":{"prompt_tokens":2,"completion_tokens":3,"cost":"0.00125"}}""")
}
