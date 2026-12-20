package com.storyglass.narration.voice.cloud

import java.math.BigDecimal

sealed interface CloudNarrationCost {
    data object InstalledNoProviderCharge : CloudNarrationCost
    data object CacheHitNoNewRequest : CloudNarrationCost
    data class Estimated(val usd: BigDecimal, val rateVersion: String) : CloudNarrationCost
    data class Unavailable(val mayHaveBeenBilled: Boolean) : CloudNarrationCost
}

object CloudNarrationCosting {
    private val inputPerMillion = BigDecimal("0.50")
    private val outputPerMillion = BigDecimal("10.00")
    fun estimate(usage: ProviderReportedUsage?, rateVersion: String?): CloudNarrationCost {
        if (usage == null || rateVersion != GeminiNarrationContract.RATE_VERSION) return CloudNarrationCost.Unavailable(true)
        val million = BigDecimal("1000000")
        val amount = BigDecimal.valueOf(usage.inputTokens).multiply(inputPerMillion)
            .add(BigDecimal.valueOf(usage.outputTokens).multiply(outputPerMillion)).divide(million)
        return CloudNarrationCost.Estimated(amount, rateVersion)
    }
}
