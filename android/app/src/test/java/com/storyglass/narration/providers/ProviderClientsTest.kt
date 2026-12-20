package com.storyglass.narration.providers

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class ProviderClientsTest {
    private val now = Instant.parse("2026-01-02T03:04:05Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    @Test fun `OpenRouter uses only current key endpoint and provider reported remainder`() {
        var endpoint = ""; var auth = ""
        val client = OpenRouterClient(ProviderTransport { url, headers -> endpoint = url; auth = headers.getValue("Authorization"); ProviderResponse(200, "{\"data\":{\"limit_remaining\":\"7.25\",\"usage\":999}}") }, clock)
        val state = client.usableQuota("FAKE0000TEST".toCharArray()) as CapabilityState.UsableQuota
        assertEquals(FixedProviderEndpoints.OPENROUTER_CURRENT_KEY, endpoint); assertEquals(BigDecimal("7.25"), state.providerReportedAmount); assertEquals(now, state.attemptedAt)
        assertTrue(auth.startsWith("Bearer "))
    }
    @Test fun `null remainder is no finite quota not inferred from usage`() {
        val state = OpenRouterClient(ProviderTransport { _, _ -> ProviderResponse(200, "{\"data\":{\"limit_remaining\":null,\"usage\":12,\"limit\":99}}") }, clock).usableQuota("FAKE0000TEST".toCharArray())
        assertTrue(state is CapabilityState.NoFiniteQuotaReported)
    }
    @Test fun `errors are secret free and provider timed`() {
        val state = OpenRouterClient(ProviderTransport { _, _ -> ProviderResponse(401, "credential rejected FAKE0000TEST") }, clock).usableQuota("FAKE0000TEST".toCharArray()) as CapabilityState.Error
        assertEquals(Provider.OPENROUTER, state.provider); assertEquals(now, state.attemptedAt); assertFalse(state.reason.contains("FAKE0000TEST"))
    }
    @Test fun `Gemini balance unsupported and model discovery separate`() {
        var endpoint = ""; val client = GeminiClient(ProviderTransport { url, _ -> endpoint = url; ProviderResponse(200, "{\"models\":[{\"name\":\"models/gemini-fake\"}]}") }, clock)
        assertTrue(client.monetaryBalance() is CapabilityState.Unsupported)
        assertEquals(listOf("gemini-fake"), client.discoverModels("UNIT0000TEST".toCharArray()).getOrThrow())
        assertEquals(FixedProviderEndpoints.GEMINI_MODELS, endpoint)
    }
    @Test fun `OpenRouter reports account credits or falls back to the key limit`() {
        val credits = OpenRouterClient(ProviderTransport { url, _ ->
            assertEquals(FixedProviderEndpoints.OPENROUTER_CREDITS, url)
            ProviderResponse(200, """{"data":{"total_credits":20,"total_usage":12.75}}""")
        }, clock).balanceOrQuota("FAKE0000TEST".toCharArray()) as CapabilityState.Balance
        assertEquals(mapOf("USD" to BigDecimal("7.25")), credits.amounts)
        val limited = OpenRouterClient(ProviderTransport { url, _ ->
            if (url == FixedProviderEndpoints.OPENROUTER_CREDITS) ProviderResponse(403, "")
            else ProviderResponse(200, """{"data":{"limit_remaining":2}}""")
        }, clock).balanceOrQuota("FAKE0000TEST".toCharArray()) as CapabilityState.UsableQuota
        assertEquals(BigDecimal("2"), limited.providerReportedAmount)
    }
    @Test fun `DeepSeek keeps provider reported balances separate by currency`() {
        val state = DeepSeekClient(ProviderTransport { url, _ ->
            assertEquals(FixedProviderEndpoints.DEEPSEEK_BALANCE, url)
            ProviderResponse(200, """{"balance_infos":[{"currency":"USD","total_balance":"7.25"},{"currency":"CNY","total_balance":"12.00"}]}""")
        }, clock).balance("FAKE0000TEST".toCharArray()) as CapabilityState.Balance
        assertEquals(Provider.DEEPSEEK, state.provider)
        assertEquals(mapOf("USD" to BigDecimal("7.25"), "CNY" to BigDecimal("12.00")), state.amounts)
    }
    @Test fun `fixed endpoints are https and exhaustive`() { assertEquals(4, FixedProviderEndpoints.all.size); assertTrue(FixedProviderEndpoints.all.all { it.startsWith("https://") }) }
}
