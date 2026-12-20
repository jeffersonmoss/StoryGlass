package com.storyglass.narration.bundle

import com.storyglass.narration.importer.Digests
import com.storyglass.narration.importer.EditionIdentity
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BundleValidatorTest {
    private val edition = EditionIdentity("a".repeat(64), "b".repeat(64), "c".repeat(64), "storyglass-epub-text-nfc-utf16-v1", 30, 2)

    @Test fun strictIntegrityCreatesTypedProvenanceButEmptyCatalogRejectsAuthentication() {
        val integrity = BundleValidator(ProductionTrustedSignerCatalog).verifyIntegrity(StagedBundle(fixture()), edition)
        assertEquals(edition, integrity.provenance.edition)
        assertEquals("d".repeat(64), integrity.provenance.sourceBibleSha256)
        assertTrue(runCatching { BundleValidator(ProductionTrustedSignerCatalog).authenticate(integrity) }.exceptionOrNull() is SecurityException)
    }

    @Test fun provenanceTamperingAndUndeclaredMemberFailClosed() {
        val tampered = fixture(provenance = provenance().toString(Charsets.UTF_8)
            .replace("d".repeat(64), "e".repeat(64)).toByteArray(),
            declaredProvenance = provenance())
        assertNotNull(runCatching { BundleValidator(ProductionTrustedSignerCatalog).verifyIntegrity(StagedBundle(tampered), edition) }.exceptionOrNull())
        val undeclared = fixture(extra = mapOf("extra.bin" to byteArrayOf(1)))
        assertNotNull(runCatching { BundleValidator(ProductionTrustedSignerCatalog).verifyIntegrity(StagedBundle(undeclared), edition) }.exceptionOrNull())
    }

    private fun fixture(
        provenance: ByteArray = provenance(),
        declaredProvenance: ByteArray = provenance,
        extra: Map<String, ByteArray> = emptyMap()
    ): File {
        val boundaries = """[{"canonicalOffset":0,"revealSequence":1},{"canonicalOffset":15,"revealSequence":2}]""".toByteArray()
        val facts = """[{"revealSequence":1,"text":"Generated early fact."},{"revealSequence":2,"text":"Generated later fact."}]""".toByteArray()
        val members = JSONArray().put(member("boundaries.json", boundaries)).put(member("facts.json", facts))
            .put(member("provenance.json", declaredProvenance))
        val editionJson = JSONObject().put("editionId", edition.editionId).put("sourceSha256", edition.sourceSha256)
            .put("canonicalSha256", edition.canonicalSha256).put("extractionProfile", edition.extractionProfile)
            .put("canonicalLength", edition.canonicalLength).put("paragraphCount", edition.paragraphCount)
        val manifest = JSONObject().put("schemaVersion", BundleValidator.SCHEMA_VERSION).put("edition", editionJson)
            .put("signerKeyId", "offline-unconfigured").put("members", members)
            .put("boundariesMember", "boundaries.json").put("factsMember", "facts.json")
            .put("provenanceMember", "provenance.json").toString().toByteArray()
        val file = kotlin.io.path.createTempFile("generated-story-bundle", ".zip").toFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            (linkedMapOf(BundleValidator.MANIFEST to manifest, BundleValidator.SIGNATURE to byteArrayOf(0),
                "boundaries.json" to boundaries, "facts.json" to facts, "provenance.json" to provenance) + extra).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        return file
    }

    private fun provenance(): ByteArray {
        val editionJson = JSONObject().put("editionId", edition.editionId).put("sourceSha256", edition.sourceSha256)
            .put("canonicalSha256", edition.canonicalSha256).put("extractionProfile", edition.extractionProfile)
            .put("canonicalLength", edition.canonicalLength).put("paragraphCount", edition.paragraphCount)
        return JSONObject().put("schemaVersion", BundleProvenanceParser.SCHEMA_VERSION).put("edition", editionJson)
            .put("sourceBibleSha256", "d".repeat(64)).put("exportProfile", BundleProvenanceParser.EXPORT_PROFILE)
            .put("bundleSchemaVersion", BundleValidator.SCHEMA_VERSION).toString().toByteArray()
    }

    private fun member(path: String, bytes: ByteArray) = JSONObject().put("path", path).put("sha256", Digests.sha256(bytes)).put("size", bytes.size)
}
