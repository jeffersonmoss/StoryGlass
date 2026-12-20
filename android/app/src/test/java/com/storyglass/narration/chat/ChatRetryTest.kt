package com.storyglass.narration.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import com.storyglass.narration.providers.ChatTransportRouter
import com.storyglass.narration.providers.Provider
import com.storyglass.narration.providers.ProviderWireResponse
import com.storyglass.narration.providers.ScriptedFakeChatTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatRetryTest {
    @Test fun failedPromptPersistsNothingAndExplicitRetryRebuildsCurrentContextOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.storyGlassDao(); dao.insertBook(BookEntity("generated", "Generated", 30, 0, 1, "fixture"))
            val fake = ScriptedFakeChatTransport(listOf(ProviderWireResponse(429, "raw", 0), ProviderWireResponse(200,
                """{"choices":[{"finish_reason":"stop","message":{"content":"generated answer"}}],"usage":{"prompt_tokens":2,"completion_tokens":3,"cost":"0.1"}}""")))
            var availabilityChecks = 0
            val coordinator = ChatCoordinator(ChatRepository(dao,
                transportRouter = ChatTransportRouter(mapOf(Provider.OPENROUTER to fake)),
                askAvailability = { availabilityChecks++; com.storyglass.narration.bundle.AskAvailability(
                    com.storyglass.narration.bundle.AskAvailabilityState.AVAILABLE, "Ask available") }))
            val key = ConversationKey("generated", BuiltInModels.OPENROUTER.id, SpoilerMode.OFF)
            assertTrue(runCatching { coordinator.ask(key, 0, BuiltInModels.OPENROUTER, "retained generated question") }.isFailure)
            assertTrue(coordinator.transcript(key, 0).isEmpty())
            assertTrue(runCatching { coordinator.resubmit(key, 0, BuiltInModels.OPENROUTER, "retained generated question", "wrong") }.isFailure)
            val result = coordinator.resubmit(key, 0, BuiltInModels.OPENROUTER, "retained generated question", RetryChargeWarning.TEXT)
            assertEquals(2, fake.callCount); assertEquals(2, availabilityChecks); assertEquals(2, result.turns.size)
        } finally { db.close() }
    }
}
