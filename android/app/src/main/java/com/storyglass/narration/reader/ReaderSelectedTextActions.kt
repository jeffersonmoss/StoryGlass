package com.storyglass.narration.reader

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.storyglass.narration.chat.ClipboardCopyResult
import com.storyglass.narration.chat.ClipboardWriter
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A half-open canonical-text range, measured in UTF-16 code units. */
data class ReaderSelectedTextRange(val startUtf16: Int, val endUtf16: Int) {
    fun normalizedFor(canonicalText: String): ReaderSelectedTextRange {
        val lower = minOf(startUtf16, endUtf16).coerceIn(0, canonicalText.length)
        val upper = maxOf(startUtf16, endUtf16).coerceIn(0, canonicalText.length)
        if (lower == upper) {
            val caret = if (canonicalText.isInsideSurrogatePair(lower)) lower - 1 else lower
            return ReaderSelectedTextRange(caret, caret)
        }
        val safeStart = if (canonicalText.isInsideSurrogatePair(lower)) lower - 1 else lower
        val safeEnd = if (canonicalText.isInsideSurrogatePair(upper)) upper + 1 else upper
        return ReaderSelectedTextRange(safeStart, safeEnd)
    }

    fun exactTextFrom(canonicalText: String): String {
        val range = normalizedFor(canonicalText)
        return canonicalText.substring(range.startUtf16, range.endUtf16)
    }
}

object ReaderSelectedTextActions {
    const val DEFAULT_MAX_COPY_BYTES = 256 * 1024
    private const val COPY_LABEL = "StoryGlass selected text"

    /** Copies only the exact canonical substring; oversized selections are rejected, never truncated. */
    fun copy(
        canonicalText: String,
        range: ReaderSelectedTextRange,
        writer: ClipboardWriter,
        maxBytes: Int = DEFAULT_MAX_COPY_BYTES
    ): ClipboardCopyResult {
        require(maxBytes >= 0) { "maxBytes must not be negative" }
        val selected = range.exactTextFrom(canonicalText)
        if (selected.isEmpty()) return ClipboardCopyResult.Empty
        val byteCount = selected.utf8ByteCount()
        if (byteCount > maxBytes) return ClipboardCopyResult.TooLarge(byteCount, maxBytes)
        return writer.write(COPY_LABEL, selected)
    }

    /** The reason Copy is disabled for [selected], or null when [copy] would accept it. */
    fun copyDisabledReason(selected: String, maxBytes: Int = DEFAULT_MAX_COPY_BYTES): String? = when {
        selected.isEmpty() -> "Select some text first"
        selected.utf8ByteCount() > maxBytes -> "Selection too large to copy; select a shorter excerpt"
        else -> null
    }

    /** The reason online search is disabled for [selected], or null when the lookup would open a browser. */
    fun searchDisabledReason(selected: String): String? {
        val query = selected.trim()
        return when {
            query.isEmpty() -> "Select some text first"
            query.length > ReaderSelectedTextLookup.MAX_SEARCH_CHARS ->
                "Select up to ${ReaderSelectedTextLookup.MAX_SEARCH_CHARS} characters to search"
            else -> null
        }
    }
}

enum class ReaderLookupResult {
    OPENED_CHROME,
    OPENED_BROWSER,
    EMPTY,
    TOO_LONG,
    NO_BROWSER
}

fun interface ReaderBrowserPlatform {
    /** Open with the requested package, or use the system's default web browser when packageName is null. */
    fun open(url: String, packageName: String?): Boolean
}

class ReaderSelectedTextLookup(private val browser: ReaderBrowserPlatform) {
    fun search(selectedText: String, wikipedia: Boolean = false): ReaderLookupResult {
        val query = selectedText.trim()
        if (query.isEmpty()) return ReaderLookupResult.EMPTY
        if (query.length > MAX_SEARCH_CHARS) return ReaderLookupResult.TOO_LONG
        val url = if (wikipedia) "https://en.wikipedia.org/wiki/Special:Search?search=" +
            URLEncoder.encode(query, StandardCharsets.UTF_8.name()) else lookupUrl(query)
        if (browser.open(url, CHROME_PACKAGE)) return ReaderLookupResult.OPENED_CHROME
        if (browser.open(url, null)) return ReaderLookupResult.OPENED_BROWSER
        return ReaderLookupResult.NO_BROWSER
    }

    companion object {
        const val MAX_SEARCH_CHARS = 512
        const val CHROME_PACKAGE = "com.android.chrome"
        private const val SEARCH_PREFIX = "https://www.google.com/search?q="

        /** Always produces a search URL, even when the selected text resembles a URL. */
        fun lookupUrl(query: String): String = SEARCH_PREFIX +
            URLEncoder.encode(query, StandardCharsets.UTF_8.name())
    }
}

/** Android adapter: launches a visible browser activity and lets the lookup dispatcher fall back if Chrome is absent. */
class AndroidReaderBrowserPlatform(context: Context) : ReaderBrowserPlatform {
    private val appContext = context.applicationContext

    override fun open(url: String, packageName: String?): Boolean = try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        if (packageName != null) intent.setPackage(packageName)
        appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: RuntimeException) {
        false
    }
}

private fun String.isInsideSurrogatePair(offset: Int): Boolean =
    offset > 0 && offset < length && this[offset - 1].isHighSurrogate() && this[offset].isLowSurrogate()

private fun String.utf8ByteCount(): Int {
    var bytes = 0
    var index = 0
    while (index < length) {
        val current = this[index]
        bytes += when {
            current.code <= 0x7f -> 1
            current.code <= 0x7ff -> 2
            current.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate() -> {
                index++
                4
            }
            current.isHighSurrogate() || current.isLowSurrogate() -> 1 // Matches UTF-8 encoder replacement for malformed UTF-16.
            else -> 3
        }
        index++
    }
    return bytes
}
