package com.storyglass.narration.providers

import com.storyglass.narration.chat.NormalizedAnswer
import com.storyglass.narration.chat.BookOnlySourceContext
import com.storyglass.narration.chat.NormalizedExchange
import com.storyglass.narration.chat.NormalizedPrompt
import com.storyglass.narration.chat.SpoilerGate
import com.storyglass.narration.chat.SpoilerMode
import com.storyglass.narration.chat.SyntheticFact
import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.models.ModelCapability
import com.storyglass.narration.models.ModelCompatibility
import com.storyglass.narration.models.ModelDefinition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.json.JSONObject
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
class ProviderPipelineTest {
    @Test fun postGateRelevanceAndHistoryAreWholeDeterministicAndWithinEveryUtf16Limit() {
        val facts = (0 until 60).map { index -> SyntheticFact(1, (if (index == 59) "lantern relevant " else "ordinary ") + "x".repeat(1_190)) }
        val history = (0 until 8).map { index -> NormalizedExchange(NormalizedPrompt("q$index" + "q".repeat(990)), NormalizedAnswer("a".repeat(990))) }
        val safe = SpoilerGate(facts).build(NormalizedPrompt("lantern"), history, SpoilerMode.OFF, 1)
        val ready = ProviderReadyRequest.afterSpoilerGate(safe)
        assertTrue(ready.safeContext.first().startsWith("lantern"))
        assertTrue(ready.safeContext.size <= 40)
        assertTrue(ready.safeContext.sumOf(String::length) <= 48_000)
        assertTrue(ready.history.size <= 6)
        assertTrue(ready.history.sumOf { it.prompt.length + it.answer.length } <= 12_000)
        assertTrue(ready.utf16Length <= 64_000)
    }

    @Test fun openRouterCodecUsesCanonicalSingleNitroAndProviderReportedDecimalCost() {
        val request = readyRequest()
        val route = ModelCompatibility.validate(BuiltInModels.OPENROUTER)
        val encoded = OpenRouterChatCodec.encode(request, route)
        assertEquals("~deepseek/deepseek-flash-latest:nitro", JSONObject(encoded).getString("model"))
        assertFalse(encoded.contains(":nitro:nitro"))
        assertFalse(JSONObject(encoded).getJSONObject("provider").getBoolean("allow_fallbacks"))
        assertEquals("deny", JSONObject(encoded).getJSONObject("provider").getString("data_collection"))
        assertTrue(JSONObject(encoded).getJSONObject("provider").getBoolean("zdr"))
        assertEquals("0.30", JSONObject(encoded).getJSONObject("provider").getJSONObject("max_price").getString("prompt"))
        assertEquals(1024, JSONObject(encoded).getInt("max_tokens"))
        assertFalse(JSONObject(encoded).getBoolean("stream"))
        val completion = OpenRouterChatCodec.decode(
            """{"choices":[{"finish_reason":"stop","message":{"content":"answer"}}],"usage":{"prompt_tokens":12,"completion_tokens":4,"cost":"0.000123400"}}""")
        assertEquals("0.000123400", completion.usage.costDecimal)
        assertEquals(CostProvenance.PROVIDER_REPORTED, completion.usage.costProvenance)
    }

    @Test fun openRouterRejectsEverySuppliedVariantAndCustomRequiresExactCapability() {
        listOf(":nitro", ":free", ":online").forEach { suffix ->
            assertThrows(IllegalArgumentException::class.java) { BuiltInModels.routedPublicId(BuiltInModels.OPENROUTER.copy(publicId = "vendor/model$suffix")) }
        }
        val unavailable = ModelDefinition("custom", "Custom", "vendor/model", Provider.OPENROUTER, false)
        assertThrows(ProviderPipelineException::class.java) { ModelCompatibility.validate(unavailable) }
        val compatible = unavailable.copy(capability = ModelCapability.CHAT_COMPLETIONS, capabilityVersion = ModelCompatibility.OPENROUTER_VERSION)
        assertEquals("vendor/model:nitro", ModelCompatibility.validate(compatible).publicId)
    }

    @Test fun geminiCodecUsesVersionedDecimalEstimateAndAnswerLimit() {
        val completion = GeminiChatCodec.decode(
            """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"${"a".repeat(16_100)}"}]}}],"usageMetadata":{"promptTokenCount":1000,"candidatesTokenCount":500,"thoughtsTokenCount":100}}""")
        assertEquals(16_000, completion.answer.text.length)
        assertEquals(CostProvenance.VERSIONED_ESTIMATE, completion.usage.costProvenance)
        assertEquals(GeminiChatCodec.PRICING_VERSION, completion.usage.pricingVersion)
        assertEquals(600, completion.usage.outputTokens)
        assertEquals(BigDecimal("0.0018"), BigDecimal(completion.usage.costDecimal))
    }

    @Test fun providerErrorsAreNormalizedAndPipelineNeverRetries() = runBlocking {
        val fake = ScriptedFakeChatTransport(listOf(ProviderWireResponse(503, "raw credential and content"),
            ProviderWireResponse(200, "unused")))
        val error = runCatching {
            ProviderPipeline.execute(SpoilerGate(emptyList()).build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 0),
                BuiltInModels.OPENROUTER, ChatTransportRouter(mapOf(Provider.OPENROUTER to fake)))
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.REJECTED, error.kind)
        assertEquals("Request rejected", error.message)
        assertEquals(1, fake.callCount)
    }

    @Test fun blankOutputFailsClosedWithoutUsageOrSyntheticAnswer() {
        val error = assertThrows(ProviderPipelineException::class.java) {
            OpenRouterChatCodec.decode("""{"choices":[{"finish_reason":"stop","message":{"content":"   "}}],"usage":{"prompt_tokens":1,"completion_tokens":1,"cost":"0.1"}}""")
        }
        assertEquals(ProviderFailureKind.INVALID_RESPONSE, error.kind)
    }

    @Test fun productionDefaultTransportIsDisabled() = runBlocking {
        val error = runCatching {
            ProviderPipeline.execute(SpoilerGate(emptyList()).build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 0),
                BuiltInModels.GEMINI, ChatTransportRouter())
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.UNAVAILABLE, error.kind)
    }

    @Test fun compatibleCustomRouteNeverClaimsCost() = runBlocking {
        val custom = BuiltInModels.OPENROUTER.copy(id = "custom", builtIn = false)
        val fake = ScriptedFakeChatTransport(listOf(ProviderWireResponse(200,
            """{"choices":[{"finish_reason":"stop","message":{"content":"answer"}}],"usage":{"prompt_tokens":2,"completion_tokens":3,"cost":"9.99"}}""")))
        val completion = ProviderPipeline.execute(SpoilerGate(emptyList()).build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 0),
            custom, ChatTransportRouter(mapOf(Provider.OPENROUTER to fake)))
        assertEquals(CostProvenance.UNAVAILABLE, completion.usage.costProvenance)
        assertEquals(null, completion.usage.costDecimal)
    }

    @Test fun bookSourceStaysASeparateUntrustedUserBlockAndIsNeverTruncatedByEitherCodec() {
        val text = "Beginning 😀 and all confirmed text. FUTURE"
        val end = text.indexOf(" FUTURE")
        val source = BookOnlySourceContext.from("Generated", text, end)
        val safe = SpoilerGate(listOf(SyntheticFact(1, "fact must not mix with book-only source")))
            .build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 1)
        val ready = ProviderReadyRequest.afterSpoilerGate(safe, source)

        assertTrue(ready.safeContext.isEmpty())
        assertTrue(requireNotNull(ready.sourceContext).contains("Beginning 😀 and all confirmed text."))
        assertFalse(requireNotNull(ready.sourceContext).contains("FUTURE"))
        val openRouter = JSONObject(OpenRouterChatCodec.encode(ready, ModelCompatibility.validate(BuiltInModels.OPENROUTER)))
        val openRouterLast = openRouter.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(openRouterLast.startsWith("[${BookOnlySourceContext.VERSION}]"))
        assertTrue(openRouterLast.endsWith("question"))
        val gemini = JSONObject(GeminiChatCodec.encode(ready, ModelCompatibility.validate(BuiltInModels.GEMINI)))
        val geminiLast = gemini.getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0).getString("text")
        assertEquals(openRouterLast, geminiLast)
    }

    @Test fun wholeRequestBudgetAcceptsEqualityRejectsOneTokenOverAndUnknownModelBeforeTransport() = runBlocking {
        val source = BookOnlySourceContext.from("Generated", "read text ".repeat(200), 2_000)
        val ready = ProviderReadyRequest.afterSpoilerGate(
            SpoilerGate(emptyList()).build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 0),
            source
        )
        val base = ProviderContextBudget(contextWindowTokens = Int.MAX_VALUE, outputReservationTokens = 1_024, safetyMarginTokens = 32)
        val required = ProviderRequestBudget.requiredTokens(ready, base).toInt()
        ProviderRequestBudget.requireFits(ready, base.copy(contextWindowTokens = required))
        val over = assertThrows(ProviderPipelineException::class.java) {
            ProviderRequestBudget.requireFits(ready, base.copy(contextWindowTokens = required - 1))
        }
        assertEquals(ProviderFailureKind.CONTEXT_TOO_LARGE, over.kind)
        assertTrue(over.userMessage.contains("Copy Book Text"))

        val custom = ModelDefinition(
            "custom", "Unknown context", "vendor/model", Provider.OPENROUTER, false,
            ModelCapability.CHAT_COMPLETIONS, ModelCompatibility.OPENROUTER_VERSION
        )
        val fake = ScriptedFakeChatTransport(listOf(ProviderWireResponse(200, "unused")))
        val unknown = runCatching {
            ProviderPipeline.execute(
                SpoilerGate(emptyList()).build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 0),
                custom,
                ChatTransportRouter(mapOf(Provider.OPENROUTER to fake)),
                source
            )
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.CONTEXT_TOO_LARGE, unknown.kind)
        assertTrue(unknown.userMessage.contains("DeepSeek Flash"))
        assertEquals(0, fake.callCount)
    }

    @Test fun pathologicalBookPrefixesFailBeforeTransportInsteadOfUsingProseAverage() = runBlocking {
        val inputs = listOf(
            deterministicHighEntropyWords(150_000),
            "A".repeat(1_200_000),
            "!@#$%^&*()".repeat(120_000),
            "😀".repeat(300_000),
            "漢".repeat(400_000)
        )

        inputs.forEach { canonical ->
            val source = BookOnlySourceContext.from("Generated", canonical, canonical.length)
            val fake = ScriptedFakeChatTransport(listOf(ProviderWireResponse(200, "unused")))
            val failure = runCatching {
                ProviderPipeline.execute(
                    SpoilerGate(emptyList()).build(
                        NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 0
                    ),
                    BuiltInModels.OPENROUTER,
                    ChatTransportRouter(mapOf(Provider.OPENROUTER to fake)),
                    source
                )
            }.exceptionOrNull() as ProviderPipelineException

            assertEquals(ProviderFailureKind.CONTEXT_TOO_LARGE, failure.kind)
            assertEquals(0, fake.callCount)
        }
    }

    private fun readyRequest() = ProviderReadyRequest.afterSpoilerGate(
        SpoilerGate(listOf(SyntheticFact(1, "safe generated fact")))
            .build(NormalizedPrompt("question"), emptyList(), SpoilerMode.OFF, 1)
    )

    private fun deterministicHighEntropyWords(wordCount: Int): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        var state = 0x1234abcdL
        return buildString(wordCount * 8) {
            repeat(wordCount) {
                repeat(7) {
                    state = (state * 1_103_515_245L + 12_345L) and 0x7fffffffL
                    append(alphabet[(state % alphabet.length).toInt()])
                }
                append(' ')
            }
        }
    }
}
