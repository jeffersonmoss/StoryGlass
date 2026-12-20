package com.storyglass.narration.bundle

import com.storyglass.narration.importer.EditionIdentity
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalBundleAcceptancePolicyTest {
    @Test fun exactLocalMarkerIsAcceptedAndEveryNearMissFailsClosed() {
        assertNotNull(BuildVariantBundleAcceptancePolicy.accept(integrity(LocalIntegrityBundleMarker.SIGNATURE_BYTES), EmptyTrustedSignerStore))
        assertTrue(runCatching {
            BuildVariantBundleAcceptancePolicy.accept(integrity("wrong\n".toByteArray()), EmptyTrustedSignerStore)
        }.exceptionOrNull() is SecurityException)
        assertTrue(runCatching {
            BuildVariantBundleAcceptancePolicy.accept(
                integrity(LocalIntegrityBundleMarker.SIGNATURE_BYTES, "storyglass-debug-local-integrity-v2"),
                EmptyTrustedSignerStore
            )
        }.exceptionOrNull() is SecurityException)
    }

    private fun integrity(signature: ByteArray, signer: String = LocalIntegrityBundleMarker.SIGNER_KEY_ID): IntegrityVerifiedBundle {
        val edition = EditionIdentity("a".repeat(64), "b".repeat(64), "c".repeat(64), "generated", 1, 1)
        return IntegrityVerifiedBundle(
            StagedBundle(File("generated.storybundle")), byteArrayOf(1), signature,
            BundleManifest(edition, signer, emptyList(), "boundaries.json", "facts.json", "provenance.json"),
            emptyMap(), BundleProvenance(edition, "d".repeat(64), "generated", "generated", "story-bundle-v1", "e".repeat(64))
        )
    }
}
