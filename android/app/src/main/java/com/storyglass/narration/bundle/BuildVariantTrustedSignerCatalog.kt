package com.storyglass.narration.bundle

import java.security.PublicKey

/** No publisher keys are bundled with this preview. */
object BuildVariantTrustedSignerCatalog : TrustedSignerStore {
    val records: List<TrustedSignerRecord> get() = ProductionTrustedSignerCatalog.records
    override fun publicKey(signerKeyId: String): PublicKey? = ProductionTrustedSignerCatalog.publicKey(signerKeyId)
}
