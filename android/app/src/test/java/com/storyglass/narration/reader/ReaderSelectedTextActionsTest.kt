package com.storyglass.narration.reader

import com.storyglass.narration.chat.ClipboardCopyResult
import com.storyglass.narration.chat.ClipboardWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSelectedTextActionsTest {
    @Test fun excessiveSelectionsNeverOpenTheBrowser() {
        val lookup = ReaderSelectedTextLookup { _, _ -> error("No browser call expected") }
        for (wiki in listOf(true, false)) {
            assertEquals(ReaderLookupResult.TOO_LONG, lookup.search("a".repeat(513), wiki))
        }
    }

    private class RecordingWriter : ClipboardWriter {
        var label: String? = null
        var text: String? = null
        var calls = 0

        override fun write(label: String, text: String): ClipboardCopyResult {
            this.label = label
            this.text = text
            calls++
            return ClipboardCopyResult.Copied(text.toByteArray(Charsets.UTF_8).size)
        }
    }

    @Test fun `range preserves exact occurrence and clamps in UTF16 units`() {
        val canonical = "first echo then echo 😀 tail"
        val secondEcho = canonical.indexOf("echo", startIndex = 12)
        val range = ReaderSelectedTextRange(secondEcho, secondEcho + 4)

        assertEquals("echo", range.exactTextFrom(canonical))
        assertEquals(
            ReaderSelectedTextRange(0, canonical.length),
            ReaderSelectedTextRange(-9, canonical.length + 8).normalizedFor(canonical)
        )
    }

    @Test fun `range expands split surrogate boundaries without splitting a code point`() {
        val canonical = "A😀B😀Z"

        assertEquals("😀B😀", ReaderSelectedTextRange(2, 5).exactTextFrom(canonical))
        assertEquals("", ReaderSelectedTextRange(2, 2).exactTextFrom(canonical))
    }

    @Test fun `copy writes exact canonical substring and reports byte limit without truncating`() {
        val canonical = "repeated word / repeated word / 😀"
        val secondStart = canonical.indexOf("repeated", startIndex = 16)
        val writer = RecordingWriter()

        val copied = ReaderSelectedTextActions.copy(
            canonical,
            ReaderSelectedTextRange(secondStart, secondStart + "repeated word".length),
            writer
        )

        assertEquals(ClipboardCopyResult.Copied("repeated word".toByteArray(Charsets.UTF_8).size), copied)
        assertEquals("repeated word", writer.text)
        assertEquals("StoryGlass selected text", writer.label)
        assertEquals(1, writer.calls)

        val tooLargeWriter = RecordingWriter()
        val tooLarge = ReaderSelectedTextActions.copy(
            "café",
            ReaderSelectedTextRange(0, 4),
            tooLargeWriter,
            maxBytes = 4
        )
        assertEquals(ClipboardCopyResult.TooLarge(5, 4), tooLarge)
        assertEquals(0, tooLargeWriter.calls)
    }

    @Test fun `copy empty selection never writes`() {
        val writer = RecordingWriter()

        assertEquals(
            ClipboardCopyResult.Empty,
            ReaderSelectedTextActions.copy("text", ReaderSelectedTextRange(2, 2), writer)
        )
        assertEquals(0, writer.calls)
    }

    @Test fun `lookup encodes UTF8 as a search query and tries Chrome before browser fallback`() {
        val calls = mutableListOf<Pair<String, String?>>()
        val browser = ReaderSelectedTextLookup(ReaderBrowserPlatform { url, packageName ->
            calls += url to packageName
            packageName == null
        })
        val query = "https://example.com/café?x=1 & y"
        val expectedUrl = "https://www.google.com/search?q=https%3A%2F%2Fexample.com%2Fcaf%C3%A9%3Fx%3D1+%26+y"

        assertEquals(ReaderLookupResult.OPENED_BROWSER, browser.search(query))
        assertEquals(listOf(expectedUrl to ReaderSelectedTextLookup.CHROME_PACKAGE, expectedUrl to null), calls)
        assertTrue(ReaderSelectedTextLookup.lookupUrl(query).startsWith("https://www.google.com/search?q="))
        assertFalse(ReaderSelectedTextLookup.lookupUrl(query).startsWith(query))
    }

    @Test fun wikipediaIsExplicitAndEncodesTheSelectionAsASearch() {
        var lastUrl = ""
        val browser = ReaderSelectedTextLookup(ReaderBrowserPlatform { url, _ -> lastUrl = url; true })
        assertEquals(ReaderLookupResult.OPENED_CHROME, browser.search("ice & café", wikipedia = true))
        assertEquals("https://en.wikipedia.org/wiki/Special:Search?search=ice+%26+caf%C3%A9", lastUrl)
    }

    @Test fun `lookup reports empty query and no browser`() {
        val calls = mutableListOf<String?>()
        val unavailable = ReaderSelectedTextLookup(ReaderBrowserPlatform { _, packageName ->
            calls += packageName
            false
        })

        assertEquals(ReaderLookupResult.EMPTY, unavailable.search("  \n "))
        assertEquals(0, calls.size)
        assertEquals(ReaderLookupResult.NO_BROWSER, unavailable.search("search this"))
        assertEquals(listOf(ReaderSelectedTextLookup.CHROME_PACKAGE, null), calls)
    }
}
