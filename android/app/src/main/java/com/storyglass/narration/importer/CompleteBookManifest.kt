package com.storyglass.narration.importer

import org.json.JSONObject

/** The outer .cb envelope adds no trust; the existing inner validators remain authoritative. */
internal data class CompleteBookMember(val path: String, val sha256: String, val byteLength: Long)
internal data class CompleteBookReadingPosition(val canonicalOffset: Int, val narrationCanonicalOffset: Int, val manualReadingPosition: Boolean)

internal data class CompleteBookManifest(
    val edition: EditionIdentity,
    val sourceName: String,
    val members: Map<String, CompleteBookMember>,
    val readingPosition: CompleteBookReadingPosition? = null,
    val readingStartOffset: Int? = null
) {
    companion object {
        const val SCHEMA = "storyglass-complete-book-v1"
        const val MANIFEST = "manifest.json"
        const val MANIFEST_LIMIT = 64L * 1024
        const val PACKAGE_LIMIT = 66L * 1024 * 1024 * 1024
        val limits = mapOf(
            "book" to 64L * 1024 * 1024,
            "storyBible" to 16L * 1024 * 1024,
            "storyBundle" to 64L * 1024 * 1024,
            "audiobook" to 65L * 1024 * 1024 * 1024
        )

        fun decode(bytes: ByteArray): CompleteBookManifest {
            require(bytes.size.toLong() in 1..MANIFEST_LIMIT) { "Complete book manifest is too large" }
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            val required = setOf("schemaVersion", "edition", "sourceName", "members")
            require(root.keysSet().containsAll(required) &&
                root.keysSet().all { it in required + setOf("readingPosition", "readingStartOffset") })
            require(root.getString("schemaVersion") == SCHEMA) { "Unsupported complete book version" }
            val sourceName = root.getString("sourceName")
            require(sourceName.length in 1..200 && sourceName.none(Char::isISOControl))
            require(SecureArchive.normalizePath(sourceName) == sourceName && '/' !in sourceName)
            val suffix = sourceName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            require(suffix.matches(Regex("[a-z0-9]{1,12}")) && suffix !in setOf("cb", "sg", "storyaudio"))
            val identity = root.getJSONObject("edition")
            require(identity.keysSet() == setOf("editionId", "sourceSha256", "canonicalSha256", "extractionProfile", "canonicalLength", "paragraphCount"))
            val edition = EditionIdentity(
                hex(identity.getString("editionId")), hex(identity.getString("sourceSha256")),
                hex(identity.getString("canonicalSha256")), identity.getString("extractionProfile"),
                integer(identity, "canonicalLength", Int.MAX_VALUE.toLong()).toInt(),
                integer(identity, "paragraphCount", Int.MAX_VALUE.toLong()).toInt()
            )
            require(edition.extractionProfile.length in 1..200 && edition.extractionProfile.none(Char::isISOControl))
            val paths = mapOf("book" to "book.$suffix", "storyBible" to "story-bible.md",
                "storyBundle" to "story-bible.storybundle", "audiobook" to "audiobook.storyaudio")
            val entries = root.getJSONObject("members")
            require("book" in entries.keysSet() && entries.keysSet().all { it in limits }) { "Complete book has missing or unknown component roles" }
            val members = paths.filterKeys { it in entries.keysSet() }.mapValues { (role, path) ->
                val value = entries.getJSONObject(role)
                require(value.keysSet() == setOf("path", "sha256", "byteLength"))
                require(value.getString("path") == path) { "Unexpected complete book member path" }
                CompleteBookMember(path, hex(value.getString("sha256")), integer(value, "byteLength", limits.getValue(role)))
            }
            require(members.getValue("book").sha256 == edition.sourceSha256) { "Source identity mismatch" }
            val resume = if (root.has("readingPosition")) root.getJSONObject("readingPosition").let { value ->
                require(value.keysSet() == setOf("canonicalOffset", "narrationCanonicalOffset", "manualReadingPosition"))
                require(value.get("manualReadingPosition") is Boolean)
                CompleteBookReadingPosition(
                    integer(value, "canonicalOffset", edition.canonicalLength.toLong(), 0).toInt(),
                    integer(value, "narrationCanonicalOffset", edition.canonicalLength.toLong(), 0).toInt(),
                    value.getBoolean("manualReadingPosition")
                )
            } else null
            val start = if (root.has("readingStartOffset"))
                integer(root, "readingStartOffset", edition.canonicalLength.toLong() - 1, 0).toInt() else null
            return CompleteBookManifest(edition, sourceName, members, resume, start)
        }

        private fun hex(value: String): String = value.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
        private fun integer(root: JSONObject, key: String, maximum: Long, minimum: Long = 1): Long {
            val value = root.get(key)
            require(value is Int || value is Long) { "Expected integer $key" }
            return (value as Number).toLong().also { require(it in minimum..maximum) }
        }
        private fun JSONObject.keysSet() = keys().asSequence().toSet()
    }
}
