package com.storyglass.narration.providers

import com.storyglass.narration.chat.NormalizedPrompt
import com.storyglass.narration.chat.BookOnlySourceContext
import com.storyglass.narration.chat.SpoilerGate
import com.storyglass.narration.chat.SpoilerMode
import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.models.ModelCompatibility
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LiveChatHttpTransportTest {
    @Test fun openRouterWireIsFixedBoundedOneAttemptAndCredentialIsCleared() = runBlocking {
        val fake = ScriptedFakeLiveChatConnection(listOf(LiveChatPostResponse(200,
            """{"choices":[{"finish_reason":"stop","message":{"content":"generated answer"}}],"usage":{"prompt_tokens":2,"completion_tokens":3,"cost":"0.0004"}}""".toByteArray())))
        val secret = "generated-test-secret".toCharArray()
        val response = LiveChatHttpTransport({ fake }, LiveCredentialSource { secret })
            .send(ready(), ModelCompatibility.validate(BuiltInModels.OPENROUTER))
        assertEquals(200, response.status)
        assertEquals(1, fake.callCount)
        val post = requireNotNull(fake.lastRequest)
        assertEquals(LiveChatWireContract.OPENROUTER_ENDPOINT, post.endpoint)
        assertEquals("Authorization", post.credentialHeader)
        assertEquals("Bearer ", post.credentialPrefix)
        assertTrue(post.body.size <= LiveChatWireContract.MAX_REQUEST_BYTES)
        assertTrue(secret.all { it == '\u0000' })
        val json = JSONObject(post.body.toString(Charsets.UTF_8))
        assertFalse(json.getJSONObject("provider").getBoolean("allow_fallbacks"))
        assertEquals("deny", json.getJSONObject("provider").getString("data_collection"))
        assertTrue(json.getJSONObject("provider").getBoolean("zdr"))
    }

    @Test fun statusesAndBodiesMapToSanitizedFailuresWithoutSecondAttempt() = runBlocking {
        listOf(401 to ProviderFailureKind.AUTHENTICATION, 429 to ProviderFailureKind.RATE_LIMITED,
            302 to ProviderFailureKind.REJECTED, 503 to ProviderFailureKind.SERVER).forEach { (status, expected) ->
            val fake = ScriptedFakeLiveChatConnection(listOf(LiveChatPostResponse(status, "raw-private".toByteArray(), 7)))
            val error = runCatching { LiveChatHttpTransport({ fake }, LiveCredentialSource { "generated-secret".toCharArray() })
                .send(ready(), ModelCompatibility.validate(BuiltInModels.OPENROUTER)) }.exceptionOrNull() as ProviderPipelineException
            assertEquals(expected, error.kind); assertEquals(1, fake.callCount); assertFalse(error.message!!.contains("raw-private"))
        }
        val huge = ScriptedFakeLiveChatConnection(listOf(LiveChatPostResponse(400, ByteArray(LiveChatWireContract.MAX_ERROR_BYTES + 1))))
        val error = runCatching { LiveChatHttpTransport({ huge }, LiveCredentialSource { "generated-secret".toCharArray() })
            .send(ready(), ModelCompatibility.validate(BuiltInModels.OPENROUTER)) }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.TOO_LARGE, error.kind)

        val contextLimit = ScriptedFakeLiveChatConnection(listOf(LiveChatPostResponse(
            400, "input token count exceeds maximum context limit".toByteArray()
        )))
        val contextError = runCatching {
            LiveChatHttpTransport({ contextLimit }, LiveCredentialSource { "generated-secret".toCharArray() })
                .send(ready(), ModelCompatibility.validate(BuiltInModels.OPENROUTER))
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.CONTEXT_TOO_LARGE, contextError.kind)
        assertFalse(contextError.message!!.contains("input token count"))
        assertEquals(1, contextLimit.callCount)
    }

    @Test fun geminiWireUsesDirectFixedEndpointAndClearsCredential() = runBlocking {
        val route = ModelCompatibility.validate(BuiltInModels.GEMINI)
        val fake = ScriptedFakeLiveChatConnection(listOf(LiveChatPostResponse(200, "{}".toByteArray())))
        val secret = "generated-gemini-secret".toCharArray()
        val response = LiveChatHttpTransport({ fake }, LiveCredentialSource { provider ->
            assertEquals(Provider.GEMINI, provider)
            secret
        }).send(ready(), route)
        assertEquals(200, response.status)
        val post = requireNotNull(fake.lastRequest)
        assertEquals(LiveChatWireContract.GEMINI_ENDPOINT, post.endpoint)
        assertEquals("x-goog-api-key", post.credentialHeader)
        assertEquals("", post.credentialPrefix)
        assertEquals(1024, JSONObject(post.body.toString(Charsets.UTF_8))
            .getJSONObject("generationConfig").getInt("maxOutputTokens"))
        assertTrue(LiveChatActivation.DIRECT_GEMINI_ANDROID_ENABLED)
        assertTrue(secret.all { it == '\u0000' })
    }

    @Test fun missingCredentialFailsAsAuthenticationWithoutConnecting() = runBlocking {
        val error = runCatching {
            LiveChatHttpTransport({ error("must not connect") }, LiveCredentialSource { error("missing") })
                .send(ready(), ModelCompatibility.validate(BuiltInModels.OPENROUTER))
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.AUTHENTICATION, error.kind)
    }

    @Test fun dialogueHeavyFourHundredThousandWordPrefixFitsBothVerifiedBudgetsAndWireBodiesUncut() {
        val canonical = "“I don't know,” she said. ".repeat(80_000) +
            "She paused—then spoke. FINAL_READ_WORD"
        val source = BookOnlySourceContext.from("Generated novel", canonical, canonical.length)
        val ready = ProviderReadyRequest.afterSpoilerGate(
            SpoilerGate(emptyList()).build(NormalizedPrompt("generated question"), emptyList(), SpoilerMode.OFF, 0),
            source
        )
        val openRoute = ModelCompatibility.validate(BuiltInModels.OPENROUTER)
        val geminiRoute = ModelCompatibility.validate(BuiltInModels.GEMINI)

        ProviderRequestBudget.requireFits(ready, openRoute)
        ProviderRequestBudget.requireFits(ready, geminiRoute)
        val openBody = LiveChatWireContract.openRouter(ready, openRoute).body
        val geminiBody = LiveChatWireContract.gemini(ready, geminiRoute).body

        assertTrue(openBody.size < LiveChatWireContract.MAX_REQUEST_BYTES)
        assertTrue(geminiBody.size < LiveChatWireContract.MAX_REQUEST_BYTES)
        assertTrue(openBody.toString(Charsets.UTF_8).contains("FINAL_READ_WORD"))
        assertTrue(geminiBody.toString(Charsets.UTF_8).contains("FINAL_READ_WORD"))
    }

    private fun ready() = ProviderReadyRequest.afterSpoilerGate(
        SpoilerGate(emptyList()).build(NormalizedPrompt("generated question"), emptyList(), SpoilerMode.OFF, 0))
}
