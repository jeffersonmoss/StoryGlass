package com.storyglass.narration.providers

import org.json.JSONObject
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.time.Clock
import java.time.Instant

data class ProviderResponse(val status: Int, val body: String)
fun interface ProviderTransport { fun get(endpoint: String, headers: Map<String, String>): ProviderResponse }

object FixedProviderEndpoints {
    const val OPENROUTER_CURRENT_KEY = "https://openrouter.ai/api/v1/key"
    const val OPENROUTER_CREDITS = "https://openrouter.ai/api/v1/credits"
    const val DEEPSEEK_BALANCE = "https://api.deepseek.com/user/balance"
    const val GEMINI_MODELS = "https://generativelanguage.googleapis.com/v1beta/models"
    val all = setOf(OPENROUTER_CURRENT_KEY, OPENROUTER_CREDITS, DEEPSEEK_BALANCE, GEMINI_MODELS)
}

class UrlConnectionTransport : ProviderTransport {
    override fun get(endpoint: String, headers: Map<String, String>): ProviderResponse {
        require(endpoint in FixedProviderEndpoints.all)
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"; connection.connectTimeout = 10_000; connection.readTimeout = 10_000
        headers.forEach(connection::setRequestProperty)
        return try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val limit = if (status in 200..299) 2 * 1024 * 1024 else 64 * 1024
            ProviderResponse(status, stream?.use { it.readProviderBody(limit).toString(Charsets.UTF_8) }.orEmpty())
        } finally { connection.disconnect() }
    }
}

class OpenRouterClient(private val transport: ProviderTransport, private val clock: Clock = Clock.systemUTC()) {
    fun balanceOrQuota(key: CharArray): CapabilityState {
        val credits = runCatching {
            val response = transport.get(FixedProviderEndpoints.OPENROUTER_CREDITS, bearer(key))
            check(response.status in 200..299)
            val data = JSONObject(response.body).getJSONObject("data")
            BigDecimal(data.getString("total_credits")) - BigDecimal(data.getString("total_usage"))
        }.getOrNull()
        return credits?.let { CapabilityState.Balance(Provider.OPENROUTER, mapOf("USD" to it), Instant.now(clock)) }
            ?: usableQuota(key)
    }

    fun usableQuota(key: CharArray): CapabilityState {
        val now = Instant.now(clock)
        val response = try { transport.get(FixedProviderEndpoints.OPENROUTER_CURRENT_KEY, bearer(key)) }
        catch (_: Exception) { return CapabilityState.Unavailable(Provider.OPENROUTER, "Provider unavailable", now) }
        if (response.status !in 200..299) return CapabilityState.Error(Provider.OPENROUTER, "Refresh failed (${response.status})", now)
        return try {
            val value = JSONObject(response.body).getJSONObject("data").opt("limit_remaining")
            if (value == null || value === JSONObject.NULL) CapabilityState.NoFiniteQuotaReported(Provider.OPENROUTER, now)
            else CapabilityState.UsableQuota(Provider.OPENROUTER, BigDecimal(value.toString()), now)
        } catch (_: Exception) { CapabilityState.Error(Provider.OPENROUTER, "Invalid provider response", now) }
    }
}

class DeepSeekClient(private val transport: ProviderTransport, private val clock: Clock = Clock.systemUTC()) {
    fun balance(key: CharArray): CapabilityState {
        val now = Instant.now(clock)
        val response = try { transport.get(FixedProviderEndpoints.DEEPSEEK_BALANCE, bearer(key)) }
        catch (_: Exception) { return CapabilityState.Unavailable(Provider.DEEPSEEK, "Provider unavailable", now) }
        if (response.status !in 200..299) return CapabilityState.Error(Provider.DEEPSEEK, "Refresh failed (${response.status})", now)
        return try {
            val balances = JSONObject(response.body).getJSONArray("balance_infos")
            val amounts = (0 until balances.length()).associate { index ->
                val entry = balances.getJSONObject(index)
                val currency = entry.getString("currency").also { require(it == "USD" || it == "CNY") }
                currency to BigDecimal(entry.getString("total_balance"))
            }
            require(amounts.isNotEmpty() && amounts.size == balances.length())
            CapabilityState.Balance(Provider.DEEPSEEK, amounts, now)
        } catch (_: Exception) { CapabilityState.Error(Provider.DEEPSEEK, "Invalid provider response", now) }
    }
}

private fun bearer(key: CharArray) = mapOf("Authorization" to "Bearer ${key.concatToString()}")

class GeminiClient(private val transport: ProviderTransport, private val clock: Clock = Clock.systemUTC()) {
    fun monetaryBalance(): CapabilityState = CapabilityState.Unsupported(Provider.GEMINI, "Gemini API keys do not expose monetary balance", Instant.now(clock))
    fun discoverModels(key: CharArray): Result<List<String>> = runCatching {
        val response = transport.get(FixedProviderEndpoints.GEMINI_MODELS, mapOf("x-goog-api-key" to key.concatToString()))
        require(response.status in 200..299) { "Model discovery failed (${response.status})" }
        val models = JSONObject(response.body).getJSONArray("models")
        (0 until models.length()).map { models.getJSONObject(it).getString("name").removePrefix("models/") }
    }
}
