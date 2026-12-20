package com.storyglass.narration.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrustedSignerCatalogTest {
    @Test fun productionCatalogIsVersionedCompileTimeAndEmpty() {
        assertEquals("storyglass-production-trust-v1-empty", ProductionTrustedSignerCatalog.CATALOG_VERSION)
        assertEquals(emptyList<TrustedSignerRecord>(), ProductionTrustedSignerCatalog.records)
        assertNull(ProductionTrustedSignerCatalog.publicKey("bundle-supplied-or-user-added"))
    }
}
