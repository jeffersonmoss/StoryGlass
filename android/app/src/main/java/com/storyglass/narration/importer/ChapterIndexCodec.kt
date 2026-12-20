package com.storyglass.narration.importer

import org.json.JSONArray
import org.json.JSONObject

object ChapterIndexCodec {
    const val SCHEMA = "storyglass-chapter-index-v1"

    fun encode(identity: EditionIdentity, index: ChapterIndex): ByteArray {
        val chapters = JSONArray()
        index.chapters.forEach { chapter ->
            chapters.put(JSONObject().put("canonicalStart", chapter.canonicalStart).put("label", chapter.label))
        }
        return JSONObject()
            .put("schema", SCHEMA)
            .put("editionId", identity.editionId)
            .put("canonicalSha256", identity.canonicalSha256)
            .put("chapters", chapters)
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray, editionId: String, canonicalSha256: String, canonicalLength: Int): ChapterIndex? =
        runCatching {
            require(bytes.size <= MAX_BYTES)
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            require(root.getString("schema") == SCHEMA)
            require(root.getString("editionId") == editionId)
            require(root.getString("canonicalSha256") == canonicalSha256)
            val values = root.getJSONArray("chapters")
            require(values.length() <= ChapterIndex.MAX_CHAPTERS)
            ChapterIndex((0 until values.length()).map { index ->
                val value = values.getJSONObject(index)
                EditionChapter(value.getInt("canonicalStart"), value.getString("label"))
            }.also { chapters -> require(chapters.all { it.canonicalStart <= canonicalLength }) })
        }.getOrNull()

    private const val MAX_BYTES = 1_048_576
}
