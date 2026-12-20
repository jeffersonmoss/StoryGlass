package com.storyglass.narration.providers

import java.math.BigDecimal
import java.time.Instant

sealed interface CapabilityState {
    val provider: Provider
    val attemptedAt: Instant
    data class Loading(override val provider: Provider, override val attemptedAt: Instant) : CapabilityState
    data class UsableQuota(override val provider: Provider, val providerReportedAmount: BigDecimal, override val attemptedAt: Instant) : CapabilityState
    data class Balance(override val provider: Provider, val amounts: Map<String, BigDecimal>, override val attemptedAt: Instant) : CapabilityState
    data class NoFiniteQuotaReported(override val provider: Provider, override val attemptedAt: Instant) : CapabilityState
    data class Unsupported(override val provider: Provider, val reason: String, override val attemptedAt: Instant) : CapabilityState
    data class Unavailable(override val provider: Provider, val reason: String, override val attemptedAt: Instant) : CapabilityState
    data class Error(override val provider: Provider, val reason: String, override val attemptedAt: Instant) : CapabilityState
    data class Stale(override val provider: Provider, val previous: CapabilityState, override val attemptedAt: Instant) : CapabilityState
}
