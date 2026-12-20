package com.storyglass.narration.bundle

/** User-supplied bundles can declare local integrity. This does not establish authorship.
 * All other identities require a trusted signature. Never downgrade a failed signature. */
object BuildVariantBundleAcceptancePolicy : BundleAcceptancePolicy {
    override fun accept(
        integrity: IntegrityVerifiedBundle,
        trustedSigners: TrustedSignerStore
    ): AuthenticatedBundle {
        if (integrity.manifest.signerKeyId == LocalIntegrityBundleMarker.SIGNER_KEY_ID &&
            integrity.signatureBytes.contentEquals(LocalIntegrityBundleMarker.SIGNATURE_BYTES)
        ) return AuthenticatedBundle(integrity)
        return SignatureRequiredBundleAcceptancePolicy.accept(integrity, trustedSigners)
    }
}
