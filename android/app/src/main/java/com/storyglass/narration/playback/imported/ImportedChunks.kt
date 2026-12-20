package com.storyglass.narration.playback.imported

import com.storyglass.narration.importer.Digests
import java.util.Locale
import java.util.regex.Pattern

data class ImportedChunk(val index: Int, val start: Int, val endExclusive: Int, val text: String) {
    init {
        require(start >= 0 && endExclusive > start && text.length == endExclusive - start)
        require(text.firstOrNull()?.isLowSurrogate() != true && text.lastOrNull()?.isHighSurrogate() != true)
    }
}

object ImportedChunker {
    const val PROFILE = "imported-tts-chunks-v1"
    const val HARD_MAX_UTF16 = 3_000
    const val OPERATIONAL_TARGET_UTF16 = 800

    fun chunk(text: String, ttsMaximum: Int): List<ImportedChunk> {
        require(text.isNotEmpty())
        val maximum = minOf(ttsMaximum, HARD_MAX_UTF16, OPERATIONAL_TARGET_UTF16).also { require(it > 0) }
        val result = mutableListOf<ImportedChunk>()
        var start = 0
        while (start < text.length) {
            val hardEnd = (start + maximum).coerceAtMost(text.length)
            val end = if (hardEnd == text.length) hardEnd else chooseBoundary(text, start, codePointSafeEnd(text, hardEnd))
            require(end > start)
            result += ImportedChunk(result.size, start, end, text.substring(start, end))
            start = end
        }
        require(result.first().start == 0 && result.last().endExclusive == text.length)
        require(result.zipWithNext().all { (a, b) -> a.endExclusive == b.start })
        return result
    }

    private fun chooseBoundary(text: String, start: Int, hardEnd: Int): Int {
        val latterHalf = start + (hardEnd - start) / 2
        // Bound the regex input to this chunk. Searching the full canonical
        // book can otherwise scan to EOF when a preferred delimiter is absent
        // in the current window; that work runs on narration activation and
        // can trigger an ANR for large books.
        val window = text.substring(start, hardEnd)
        fun lastMatch(pattern: Pattern, continuesAtEnd: (Char) -> Boolean): Int? {
            // Reuse one native matcher: Kotlin MatchResult.next creates another
            // matcher/input copy for each match on Android.
            val matcher = pattern.matcher(window)
            var last: Int? = null
            while (matcher.find()) {
                val end = start + matcher.end()
                // Preserve the old greedy run when it crosses the slice edge.
                if (end >= latterHalf && (end < hardEnd || hardEnd == text.length ||
                        !continuesAtEnd(text[hardEnd]))) last = end
            }
            return last
        }
        return lastMatch(PARAGRAPH_BREAK) { it == '\n' }
            ?: lastMatch(SENTENCE_BREAK, ::isRegexWhitespace)
            ?: lastMatch(WORD_BREAK, ::isRegexWhitespace)
            ?: hardEnd
    }

    private fun isRegexWhitespace(char: Char): Boolean = WORD_BREAK.matcher(char.toString()).matches()

    private val PARAGRAPH_BREAK = Pattern.compile("\\n\\n+")
    private val SENTENCE_BREAK = Pattern.compile("[.!?][\\\"'’”)]*\\s+")
    private val WORD_BREAK = Pattern.compile("\\s+")

    private fun codePointSafeEnd(text: String, proposed: Int): Int =
        if (proposed in 1 until text.length && text[proposed - 1].isHighSurrogate() && text[proposed].isLowSurrogate()) proposed - 1 else proposed
}

data class ImportedVoiceProfile(val localeTag: String, val enginePackage: String, val engineVersion: String, val voiceName: String)

object ImportedChunkIdentity {
    fun digest(editionId: String, canonicalSha256: String, chunk: ImportedChunk, voice: ImportedVoiceProfile): String {
        val subdigest = Digests.sha256(chunk.text.toByteArray(Charsets.UTF_8))
        val material = listOf(editionId, canonicalSha256, chunk.index.toString(), chunk.start.toString(), chunk.endExclusive.toString(),
            ImportedChunker.PROFILE, subdigest, voice.localeTag, voice.enginePackage, voice.engineVersion, voice.voiceName)
            .joinToString("\n")
        return Digests.sha256(material.toByteArray(Charsets.UTF_8))
    }
}
