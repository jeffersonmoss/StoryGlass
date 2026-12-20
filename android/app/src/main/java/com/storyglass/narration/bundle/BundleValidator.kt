package com.storyglass.narration.bundle

import com.storyglass.narration.importer.Digests
import com.storyglass.narration.importer.EditionIdentity
import com.storyglass.narration.importer.ImportFailure
import com.storyglass.narration.importer.SecureArchive
import org.json.JSONArray
import org.json.JSONObject
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey

fun interface TrustedSignerStore {
    fun publicKey(signerKeyId: String): PublicKey?
}

object EmptyTrustedSignerStore : TrustedSignerStore {
    override fun publicKey(signerKeyId: String): PublicKey? = null
}

class BundleValidator(private val trustedSigners: TrustedSignerStore) {
    fun verifyIntegrity(staged: StagedBundle, expectedEdition: EditionIdentity): IntegrityVerifiedBundle {
        SecureArchive(staged.file, 128, 4L * 1024 * 1024, 16L * 1024 * 1024).use { archive ->
            if (archive.names.contains("META-INF/encryption.xml")) throw ImportFailure.Unsupported()
            val manifestBytes = archive.bytes(MANIFEST)
            val signatureBytes = archive.bytes(SIGNATURE)
            val manifest = parseManifest(manifestBytes)
            require(manifest.edition == expectedEdition) { "Bundle edition mismatch" }
            require(manifest.members.map { it.path }.toSet().size == manifest.members.size) { "Duplicate declared member" }
            val expectedNames = manifest.members.map { it.path }.toSet() + setOf(MANIFEST, SIGNATURE)
            require(archive.names == expectedNames) { "Undeclared or missing bundle member" }
            val verified = linkedMapOf<String, ByteArray>()
            manifest.members.forEach { member ->
                val bytes = archive.bytes(member.path)
                require(bytes.size.toLong() == member.size) { "Bundle member size mismatch" }
                require(Digests.sha256(bytes) == member.sha256) { "Bundle member digest mismatch" }
                verified[member.path] = bytes
            }
            require(manifest.boundariesMember in verified && manifest.factsMember in verified && manifest.provenanceMember in verified)
            val provenance = BundleProvenanceParser.parse(verified.getValue(manifest.provenanceMember), expectedEdition)
            return IntegrityVerifiedBundle(staged, manifestBytes, signatureBytes, manifest, verified, provenance)
        }
    }

    fun authenticate(integrity: IntegrityVerifiedBundle): AuthenticatedBundle {
        val key = trustedSigners.publicKey(integrity.manifest.signerKeyId) ?: throw SecurityException("Unknown bundle signer")
        require(key is ECPublicKey && key.params.curve.field.fieldSize == 256) { "Signer must be P-256" }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(key)
        verifier.update(integrity.manifestBytes)
        if (!verifier.verify(integrity.signatureBytes)) throw SecurityException("Invalid bundle signature")
        return AuthenticatedBundle(integrity)
    }

    private fun parseManifest(bytes: ByteArray): BundleManifest {
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        require(root.getString("schemaVersion") == "story-bundle-v1")
        require(root.keysSet() == setOf("schemaVersion", "edition", "signerKeyId", "members", "boundariesMember", "factsMember", "provenanceMember"))
        val editionJson = root.getJSONObject("edition")
        require(editionJson.keysSet() == setOf("editionId", "sourceSha256", "canonicalSha256", "extractionProfile", "canonicalLength", "paragraphCount"))
        val edition = EditionIdentity(
            hex(editionJson.getString("editionId")), hex(editionJson.getString("sourceSha256")),
            hex(editionJson.getString("canonicalSha256")), editionJson.getString("extractionProfile"),
            editionJson.getInt("canonicalLength"), editionJson.getInt("paragraphCount")
        )
        require(edition.canonicalLength > 0 && edition.paragraphCount > 0)
        val memberArray = root.getJSONArray("members")
        require(memberArray.length() in 2..126)
        val members = (0 until memberArray.length()).map { index ->
            val item = memberArray.getJSONObject(index)
            require(item.keysSet() == setOf("path", "sha256", "size"))
            BundleMember(SecureArchive.normalizePath(item.getString("path")), hex(item.getString("sha256")), item.getLong("size").also { require(it in 1..4L * 1024 * 1024) })
        }
        val boundaries = SecureArchive.normalizePath(root.getString("boundariesMember"))
        val facts = SecureArchive.normalizePath(root.getString("factsMember"))
        val provenance = SecureArchive.normalizePath(root.getString("provenanceMember"))
        val signer = root.getString("signerKeyId").also { require(it.matches(Regex("[A-Za-z0-9._-]{1,80}"))) }
        return BundleManifest(edition, signer, members, boundaries, facts, provenance)
    }

    private fun hex(value: String): String = value.lowercase().also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    private fun JSONObject.keysSet(): Set<String> = keys().asSequence().toSet()

    companion object {
        const val SCHEMA_VERSION = "story-bundle-v1"
        const val MANIFEST = "manifest.json"
        const val SIGNATURE = "manifest.sig"
    }
}
