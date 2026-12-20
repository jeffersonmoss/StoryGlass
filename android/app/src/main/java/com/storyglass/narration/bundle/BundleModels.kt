package com.storyglass.narration.bundle

import com.storyglass.narration.chat.BoundaryMapper
import com.storyglass.narration.chat.EditionBoundary
import com.storyglass.narration.chat.SpoilerFact
import com.storyglass.narration.chat.SpoilerRoutingContext
import com.storyglass.narration.importer.EditionIdentity
import java.io.File

class StagedBundle internal constructor(internal val file: File)

data class BundleMember(val path: String, val sha256: String, val size: Long)

data class BundleManifest(
    val edition: EditionIdentity,
    val signerKeyId: String,
    val members: List<BundleMember>,
    val boundariesMember: String,
    val factsMember: String,
    val provenanceMember: String
)

class IntegrityVerifiedBundle internal constructor(
    internal val staged: StagedBundle,
    internal val manifestBytes: ByteArray,
    internal val signatureBytes: ByteArray,
    val manifest: BundleManifest,
    internal val verifiedMembers: Map<String, ByteArray>,
    val provenance: BundleProvenance
)

class AuthenticatedBundle internal constructor(
    internal val integrity: IntegrityVerifiedBundle
) {
    fun validatedEditionContext(): ValidatedEditionContext {
        val manifest = integrity.manifest
        val boundaries = BundlePayloadParser.boundaries(integrity.verifiedMembers.getValue(manifest.boundariesMember), manifest.edition.canonicalLength)
        val facts = BundlePayloadParser.facts(integrity.verifiedMembers.getValue(manifest.factsMember))
        require(facts.isNotEmpty() && boundaries.isNotEmpty())
        require(facts.maxOf { it.revealSequence } <= boundaries.maxOf { it.revealSequence })
        return ValidatedEditionContext.fromAuthenticated(this, boundaries, facts)
    }
}

/** Legacy marker for user-created files. Both fields must match exactly. */
object LocalIntegrityBundleMarker {
    const val SIGNER_KEY_ID = "storyglass-debug-local-integrity-v1"
    val SIGNATURE_BYTES = "$SIGNER_KEY_ID\n".toByteArray(Charsets.UTF_8)
}

class ValidatedEditionContext private constructor(
    val editionId: String,
    override val boundaryMapper: BoundaryMapper,
    override val facts: List<SpoilerFact>
) : SpoilerRoutingContext {
    companion object {
        internal fun fromAuthenticated(
            authenticated: AuthenticatedBundle,
            boundaries: List<EditionBoundary>,
            facts: List<SpoilerFact>
        ) = ValidatedEditionContext(authenticated.integrity.manifest.edition.editionId, BoundaryMapper(boundaries), facts)
    }
}
