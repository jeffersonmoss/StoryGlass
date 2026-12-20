package com.storyglass.narration.importer

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal data class DecodedRtf(val title: String?, val paragraphs: List<String>)

/** Bounded plain-text RTF reader. It never evaluates fields, objects, or embedded resources. */
internal object RtfTextDecoder {
    fun decode(bytes: ByteArray): DecodedRtf {
        if (bytes.size < 6 || !bytes.copyOfRange(0, minOf(bytes.size, 6)).toString(Charsets.US_ASCII).startsWith("{\\rtf")) {
            throw ImportFailure.Malformed(MalformedStage.RTF)
        }
        val output = mutableListOf<String>()
        val paragraph = StringBuilder()
        val stack = ArrayDeque<State>()
        var state = State()
        var index = 0
        var pendingFallback = 0

        fun flush() {
            CanonicalEditionBuilder.normalize(paragraph.toString()).takeIf(String::isNotBlank)?.let(output::add)
            paragraph.clear()
        }

        while (index < bytes.size) {
            when (val byte = bytes[index].toInt() and 0xff) {
                '{'.code -> {
                    if (stack.size >= MAX_DEPTH) throw ImportFailure.TooLarge()
                    stack.addLast(state.copy())
                    index++
                }
                '}'.code -> {
                    state = stack.removeLastOrNull() ?: throw ImportFailure.Malformed(MalformedStage.RTF)
                    index++
                }
                '\\'.code -> {
                    index++
                    if (index >= bytes.size) break
                    when (val escaped = bytes[index].toInt() and 0xff) {
                        '\\'.code, '{'.code, '}'.code -> {
                            if (!state.skip && pendingFallback == 0) paragraph.append(escaped.toChar())
                            else if (pendingFallback > 0) pendingFallback--
                            index++
                        }
                        '\''.code -> {
                            if (index + 2 >= bytes.size) throw ImportFailure.Malformed(MalformedStage.RTF)
                            val value = bytes.copyOfRange(index + 1, index + 3).toString(Charsets.US_ASCII).toIntOrNull(16)
                                ?: throw ImportFailure.Malformed(MalformedStage.RTF)
                            if (!state.skip && pendingFallback == 0) paragraph.append(decodeByte(value, state.codePage))
                            else if (pendingFallback > 0) pendingFallback--
                            index += 3
                        }
                        '*'.code -> {
                            state.pendingDestination = true
                            index++
                        }
                        '~'.code -> {
                            if (!state.skip) paragraph.append(' ')
                            index++
                        }
                        '_'.code -> {
                            if (!state.skip) paragraph.append('-')
                            index++
                        }
                        '-'.code -> index++
                        else -> {
                            if (escaped.toChar().isLetter()) {
                                val wordStart = index
                                while (index < bytes.size && (bytes[index].toInt() and 0xff).toChar().isLetter()) index++
                                val word = bytes.copyOfRange(wordStart, index).toString(Charsets.US_ASCII).lowercase()
                                var sign = 1
                                if (index < bytes.size && bytes[index].toInt().toChar() == '-') { sign = -1; index++ }
                                val numberStart = index
                                while (index < bytes.size && (bytes[index].toInt() and 0xff).toChar().isDigit()) index++
                                val parameter = if (index > numberStart) {
                                    bytes.copyOfRange(numberStart, index).toString(Charsets.US_ASCII).toInt() * sign
                                } else null
                                if (index < bytes.size && bytes[index].toInt().toChar() == ' ') index++
                                applyControl(word, parameter, state, paragraph, ::flush).also { fallback ->
                                    if (fallback != null) pendingFallback = fallback
                                }
                            } else {
                                index++
                            }
                        }
                    }
                }
                '\r'.code, '\n'.code -> index++
                else -> {
                    if (!state.skip) {
                        if (pendingFallback > 0) pendingFallback-- else paragraph.append(decodeByte(byte, state.codePage))
                    }
                    index++
                }
            }
        }
        if (stack.isNotEmpty()) throw ImportFailure.Malformed(MalformedStage.RTF)
        flush()
        return DecodedRtf(null, output)
    }

    private fun applyControl(
        word: String,
        parameter: Int?,
        state: State,
        output: StringBuilder,
        flush: () -> Unit
    ): Int? {
        if (state.pendingDestination) {
            state.pendingDestination = false
            state.skip = true
        }
        if (word in SKIPPED_DESTINATIONS) state.skip = true
        when (word) {
            "ansicpg" -> parameter?.let { state.codePage = it }
            "uc" -> parameter?.let { state.unicodeFallback = it.coerceIn(0, 16) }
            "u" -> if (!state.skip && parameter != null) {
                output.append((parameter and 0xffff).toChar())
                return state.unicodeFallback
            }
            "par", "sect", "page" -> if (!state.skip) flush()
            "line", "tab", "emdash", "endash", "bullet" -> if (!state.skip) output.append(
                when (word) { "emdash" -> '—'; "endash" -> '–'; "bullet" -> '•'; else -> ' ' }
            )
            "lquote", "rquote" -> if (!state.skip) output.append(if (word == "lquote") '‘' else '’')
            "ldblquote", "rdblquote" -> if (!state.skip) output.append(if (word == "ldblquote") '“' else '”')
            "bin" -> throw ImportFailure.Unsupported("RTF files with embedded binary payloads are not supported.")
        }
        return null
    }

    private fun decodeByte(value: Int, codePage: Int): String {
        if (value < 0x80) return value.toChar().toString()
        val charset = runCatching { Charset.forName("windows-$codePage") }.getOrElse { Charset.forName("windows-1252") }
        return charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .decode(ByteBuffer.wrap(byteArrayOf(value.toByte())))
            .toString()
    }

    private data class State(
        var skip: Boolean = false,
        var pendingDestination: Boolean = false,
        var unicodeFallback: Int = 1,
        var codePage: Int = 1252
    )

    private val SKIPPED_DESTINATIONS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header", "headerl", "headerr",
        "footer", "footerl", "footerr", "field", "fldinst", "datastore", "themedata", "xmlnstbl"
    )
    private const val MAX_DEPTH = 256
}
