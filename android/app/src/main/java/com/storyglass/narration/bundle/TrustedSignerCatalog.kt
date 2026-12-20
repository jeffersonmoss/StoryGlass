package com.storyglass.narration.bundle

import com.storyglass.narration.importer.Digests
import java.security.KeyFactory
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

data class TrustedSignerRecord(val keyId: String, val spkiSha256: String, val x509SpkiBase64: String)

object ProductionTrustedSignerCatalog : TrustedSignerStore {
    const val CATALOG_VERSION = "storyglass-production-trust-v1-empty"
    val records: List<TrustedSignerRecord> = emptyList()

    override fun publicKey(signerKeyId: String): PublicKey? {
        val record = records.singleOrNull { it.keyId == signerKeyId } ?: return null
        val bytes = Base64.getDecoder().decode(record.x509SpkiBase64)
        require(Digests.sha256(bytes) == record.spkiSha256)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)).also {
            require(it is ECPublicKey && it.params.curve.field.fieldSize == 256)
        }
    }
}
