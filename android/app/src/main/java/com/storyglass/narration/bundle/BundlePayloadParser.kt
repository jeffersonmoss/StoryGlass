package com.storyglass.narration.bundle

import com.storyglass.narration.chat.EditionBoundary
import com.storyglass.narration.chat.SpoilerFact
import org.json.JSONArray
import java.text.Normalizer

internal object BundlePayloadParser {
    fun boundaries(bytes: ByteArray, canonicalLength: Int): List<EditionBoundary> {
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        require(array.length() in 1..100_000)
        val result = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            require(item.keys().asSequence().toSet() == setOf("canonicalOffset", "revealSequence"))
            EditionBoundary(item.getInt("canonicalOffset"), item.getInt("revealSequence"))
        }
        require(result.first().canonicalOffset == 0)
        require(result.all { it.canonicalOffset in 0..canonicalLength && it.revealSequence >= 0 })
        require(result.zipWithNext().all { (a, b) -> a.canonicalOffset < b.canonicalOffset && a.revealSequence <= b.revealSequence })
        return result
    }

    fun facts(bytes: ByteArray): List<SpoilerFact> {
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        require(array.length() in 1..100_000)
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            require(item.keys().asSequence().toSet() == setOf("revealSequence", "text"))
            val text = Normalizer.normalize(item.getString("text"), Normalizer.Form.NFC)
                .replace(Regex("[\\p{Z}\\s]+"), " ").trim()
            require(text.isNotBlank() && text.length <= 8_000)
            SpoilerFact(item.getInt("revealSequence").also { require(it >= 0) }, text)
        }
    }
}
