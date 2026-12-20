package com.storyglass.narration.bundle

import java.security.interfaces.ECPublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildVariantTrustedSignerCatalogTest {
    @Test fun debugCatalogIsPublicOnlyBoundedAndProductionCatalogRemainsEmpty() {
        assertTrue(ProductionTrustedSignerCatalog.records.isEmpty())
        assertTrue(BuildVariantTrustedSignerCatalog.records.size <= 1)
        BuildVariantTrustedSignerCatalog.records.singleOrNull()?.let { record ->
            val key = BuildVariantTrustedSignerCatalog.publicKey(record.keyId)
            assertTrue(key is ECPublicKey && key.params.curve.field.fieldSize == 256)
        }
        assertEquals(null, BuildVariantTrustedSignerCatalog.publicKey("not-campaign-trust"))
    }
}
