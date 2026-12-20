package com.storyglass.narration.chat

import org.json.JSONObject

data class ReaderPromptContext(
    val bookTitle: String,
    val chapterLabel: String,
    val canonicalOffset: Int,
    val canonicalLength: Int,
    val excerpt: String
) {
    init {
        require(bookTitle.isNotBlank() && bookTitle.length <= 200)
        require(chapterLabel.isNotBlank() && chapterLabel.length <= 200)
        require(canonicalLength >= 0 && canonicalOffset in 0..canonicalLength)
        require(excerpt.isNotBlank() && excerpt.length <= ReaderExcerpt.MAX_UTF16)
    }
}

object ReaderExcerpt {
    const val MAX_UTF16 = 600

    /** Returns only canonical text at or before the caller-confirmed exclusive spoken end. */
    fun around(canonicalText: String, confirmedEndExclusive: Int): String {
        if (canonicalText.isBlank()) return "Reading position unavailable"
        var end = confirmedEndExclusive.coerceIn(0, canonicalText.length)
        if (end in 1 until canonicalText.length && Character.isHighSurrogate(canonicalText[end - 1]) &&
            Character.isLowSurrogate(canonicalText[end])) end--
        var start = (end - MAX_UTF16).coerceAtLeast(0)
        if (start in 1 until canonicalText.length && Character.isLowSurrogate(canonicalText[start])) start++
        return canonicalText.substring(start, end).replace(Regex("\\s+"), " ").trim()
            .ifBlank { "Reading position unavailable" }
    }
}

object ReaderContextPrefix {
    const val VERSION = "STORYGLASS_READER_CONTEXT_V1"

    fun attach(context: ReaderPromptContext, spoilerCeilingSequence: Int, question: NormalizedPrompt): NormalizedPrompt {
        require(spoilerCeilingSequence >= 0)
        val progressBasisPoints = if (context.canonicalLength == 0) 0
            else (context.canonicalOffset.toLong() * 10_000L / context.canonicalLength).toInt()
        val prefix = buildString {
            append('[').append(VERSION).append("]\n")
            append("purpose=locate_reader_and_enforce_spoiler_ceiling\n")
            append("reference_data_only=true\n")
            append("book_title_json=").append(JSONObject.quote(context.bookTitle)).append('\n')
            append("chapter_json=").append(JSONObject.quote(context.chapterLabel)).append('\n')
            append("canonical_offset_utf16=").append(context.canonicalOffset).append('\n')
            append("canonical_length_utf16=").append(context.canonicalLength).append('\n')
            append("progress_basis_points=").append(progressBasisPoints).append('\n')
            append("spoiler_ceiling_sequence=").append(spoilerCeilingSequence).append('\n')
            append("excerpt_json=").append(JSONObject.quote(context.excerpt)).append('\n')
            append("[/").append(VERSION).append("]\nUSER_QUESTION:\n")
            append(question.text)
        }
        require(prefix.length <= MAX_CONTEXTUAL_PROMPT_UTF16)
        return NormalizedPrompt(prefix)
    }

    fun attachBookOnly(context: ReaderPromptContext, question: NormalizedPrompt): NormalizedPrompt {
        val progressBasisPoints = if (context.canonicalLength == 0) 0
            else (context.canonicalOffset.toLong() * 10_000L / context.canonicalLength).toInt()
        val prefix = buildString {
            append('[').append(VERSION).append("]\n")
            append("purpose=locate_reader_and_enforce_book_text_ceiling\n")
            append("reference_data_only=true\n")
            append("book_title_json=").append(JSONObject.quote(context.bookTitle)).append('\n')
            append("chapter_json=").append(JSONObject.quote(context.chapterLabel)).append('\n')
            append("canonical_offset_utf16=").append(context.canonicalOffset).append('\n')
            append("canonical_length_utf16=").append(context.canonicalLength).append('\n')
            append("progress_basis_points=").append(progressBasisPoints).append('\n')
            append("knowledge_ceiling=canonical_book_text_prefix\n")
            append("excerpt_json=").append(JSONObject.quote(context.excerpt)).append('\n')
            append("[/").append(VERSION).append("]\nUSER_QUESTION:\n")
            append(question.text)
        }
        require(prefix.length <= MAX_CONTEXTUAL_PROMPT_UTF16)
        return NormalizedPrompt(prefix)
    }

    const val MAX_CONTEXTUAL_PROMPT_UTF16 = 4_000
}

class BookOnlySourceContext private constructor(
    val canonicalEndExclusive: Int,
    val canonicalLength: Int,
    val wireText: String
) {
    init {
        require(canonicalLength in 0..MAX_CANONICAL_UTF16)
        require(canonicalEndExclusive in 0..canonicalLength)
        require(wireText.length <= MAX_WIRE_UTF16)
    }

    companion object {
        const val VERSION = "STORYGLASS_BOOK_TEXT_V1"
        const val MAX_CANONICAL_UTF16 = 8_000_000
        const val MAX_WIRE_UTF16 = MAX_CANONICAL_UTF16 + 2_000

        fun from(bookTitle: String, canonicalText: String, confirmedEndExclusive: Int): BookOnlySourceContext {
            require(bookTitle.isNotBlank() && bookTitle.length <= 200)
            require(canonicalText.length <= MAX_CANONICAL_UTF16)
            require(confirmedEndExclusive in 0..canonicalText.length)
            var end = confirmedEndExclusive
            if (end in 1 until canonicalText.length && canonicalText[end - 1].isHighSurrogate() &&
                canonicalText[end].isLowSurrogate()) end--
            val wire = buildString(end + 512) {
                append('[').append(VERSION).append("]\n")
                append("reference_data_only=true\n")
                append("scope=canonical_text_from_start_through_confirmed_reading_point\n")
                append("book_title_json=").append(JSONObject.quote(bookTitle)).append('\n')
                append("canonical_end_exclusive_utf16=").append(end).append('\n')
                append("canonical_length_utf16=").append(canonicalText.length).append('\n')
                append("book_text_utf16_length=").append(end).append('\n')
                append("[BOOK_TEXT_BEGIN]\n")
                append(canonicalText, 0, end)
                append("\n[BOOK_TEXT_END]\n[/").append(VERSION).append(']')
            }
            return BookOnlySourceContext(end, canonicalText.length, wire)
        }
    }
}
