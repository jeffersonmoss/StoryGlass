package com.storyglass.narration.bundle

import com.storyglass.narration.importer.Digests
import com.storyglass.narration.importer.EditionIdentity
import org.json.JSONObject

data class BundleProvenance(
    val edition: EditionIdentity,
    val sourceBibleSha256: String,
    val exportProfile: String,
    val provenanceSchemaVersion: String,
    val bundleSchemaVersion: String,
    val provenanceSha256: String
)

object BundleProvenanceParser {
    const val SCHEMA_VERSION = "story-bundle-provenance-v1"
    const val EXPORT_PROFILE = "storyglass-story-bible-export-v1"

    fun parse(bytes: ByteArray, expectedEdition: EditionIdentity): BundleProvenance {
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        require(root.keysSet() == setOf("schemaVersion", "edition", "sourceBibleSha256", "exportProfile", "bundleSchemaVersion"))
        require(root.getString("schemaVersion") == SCHEMA_VERSION)
        require(root.getString("exportProfile") == EXPORT_PROFILE)
        require(root.getString("bundleSchemaVersion") == BundleValidator.SCHEMA_VERSION)
        val editionJson = root.getJSONObject("edition")
        require(editionJson.keysSet() == setOf("editionId", "sourceSha256", "canonicalSha256", "extractionProfile", "canonicalLength", "paragraphCount"))
        val edition = EditionIdentity(
            hex(editionJson.getString("editionId")), hex(editionJson.getString("sourceSha256")),
            hex(editionJson.getString("canonicalSha256")), editionJson.getString("extractionProfile"),
            editionJson.getInt("canonicalLength"), editionJson.getInt("paragraphCount")
        )
        require(edition == expectedEdition)
        return BundleProvenance(edition, hex(root.getString("sourceBibleSha256")), EXPORT_PROFILE,
            SCHEMA_VERSION, BundleValidator.SCHEMA_VERSION, Digests.sha256(bytes))
    }

    private fun hex(value: String) = value.lowercase().also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    private fun JSONObject.keysSet(): Set<String> = keys().asSequence().toSet()
}
