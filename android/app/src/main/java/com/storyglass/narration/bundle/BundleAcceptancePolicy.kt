package com.storyglass.narration.bundle

/** Selects authentication policy without weakening BundleValidator's integrity checks. */
fun interface BundleAcceptancePolicy {
    fun accept(integrity: IntegrityVerifiedBundle, trustedSigners: TrustedSignerStore): AuthenticatedBundle
}

object SignatureRequiredBundleAcceptancePolicy : BundleAcceptancePolicy {
    override fun accept(
        integrity: IntegrityVerifiedBundle,
        trustedSigners: TrustedSignerStore
    ): AuthenticatedBundle = BundleValidator(trustedSigners).authenticate(integrity)
}
