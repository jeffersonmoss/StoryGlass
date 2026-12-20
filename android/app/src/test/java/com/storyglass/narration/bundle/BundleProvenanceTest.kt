package com.storyglass.narration.bundle

import com.storyglass.narration.importer.EditionIdentity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BundleProvenanceTest {
    private val edition = EditionIdentity("a".repeat(64), "b".repeat(64), "c".repeat(64), "profile-v1", 20, 1)

    @Test fun exactGeneratedProvenanceBindsEditionBibleAndProfiles() {
        val parsed = BundleProvenanceParser.parse(bytes(), edition)
        assertEquals(edition, parsed.edition)
        assertEquals("d".repeat(64), parsed.sourceBibleSha256)
        assertEquals(BundleProvenanceParser.EXPORT_PROFILE, parsed.exportProfile)
    }

    @Test fun extraFieldsAndEditionMismatchFailClosed() {
        val extra = JSONObject(bytes().toString(Charsets.UTF_8)).put("path", "forbidden").toString().toByteArray()
        assertThrows(IllegalArgumentException::class.java) { BundleProvenanceParser.parse(extra, edition) }
        assertThrows(IllegalArgumentException::class.java) { BundleProvenanceParser.parse(bytes(), edition.copy(canonicalLength = 21)) }
    }

    private fun bytes(): ByteArray {
        val identity = JSONObject().put("editionId", edition.editionId).put("sourceSha256", edition.sourceSha256)
            .put("canonicalSha256", edition.canonicalSha256).put("extractionProfile", edition.extractionProfile)
            .put("canonicalLength", edition.canonicalLength).put("paragraphCount", edition.paragraphCount)
        return JSONObject().put("schemaVersion", BundleProvenanceParser.SCHEMA_VERSION).put("edition", identity)
            .put("sourceBibleSha256", "d".repeat(64)).put("exportProfile", BundleProvenanceParser.EXPORT_PROFILE)
            .put("bundleSchemaVersion", BundleValidator.SCHEMA_VERSION).toString().toByteArray()
    }
}
