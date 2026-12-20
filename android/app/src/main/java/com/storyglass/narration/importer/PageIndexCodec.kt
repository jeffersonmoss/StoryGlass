package com.storyglass.narration.importer

import org.json.JSONArray
import org.json.JSONObject

object PageIndexCodec {
    const val SCHEMA = "storyglass-page-index-v1"

    fun encode(identity: EditionIdentity, index: PageIndex): ByteArray {
        val pages = JSONArray()
        index.pages.forEach { page ->
            pages.put(JSONObject().put("canonicalStart", page.canonicalStart).put("label", page.label))
        }
        return JSONObject()
            .put("schema", SCHEMA)
            .put("editionId", identity.editionId)
            .put("canonicalSha256", identity.canonicalSha256)
            .put("estimated", index.estimated)
            .put("pages", pages)
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray, editionId: String, canonicalSha256: String, canonicalLength: Int): PageIndex? =
        runCatching {
            require(bytes.size <= MAX_BYTES)
            val root = JSONObject(bytes.toString(Charsets.UTF_8))
            require(root.getString("schema") == SCHEMA)
            require(root.getString("editionId") == editionId)
            require(root.getString("canonicalSha256") == canonicalSha256)
            val values = root.getJSONArray("pages")
            require(values.length() <= PageIndex.MAX_PAGES)
            PageIndex((0 until values.length()).map { index ->
                val value = values.getJSONObject(index)
                EditionPage(value.getInt("canonicalStart"), value.getString("label"))
            }.also { pages -> require(pages.all { it.canonicalStart <= canonicalLength }) }, root.getBoolean("estimated"))
        }.getOrNull()

    private const val MAX_BYTES = 2_097_152
}
