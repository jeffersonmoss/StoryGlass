package com.storyglass.narration.reader

import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderDefinitionRulesTest {
    private val entry = DictionaryEntry("harbor", "HAR-ber", "a sheltered port\na refuge\nto shelter\nto conceal")

    @Test fun `personal dictionary wins and english is used only when it is absent`() {
        val opened = mutableListOf<String>()
        val personal = OfflineDictionary.lookupWithFallback("harbor") { asset, _ -> opened += asset; listOf(entry) }
        assertEquals(DictionaryLookup.Found(listOf(entry)), personal)
        assertEquals(listOf(OfflineDictionary.PERSONAL_ASSET), opened)

        opened.clear()
        val fallback = OfflineDictionary.lookupWithFallback("harbor") { asset, _ ->
            opened += asset
            if (asset == OfflineDictionary.PERSONAL_ASSET) throw FileNotFoundException(asset) else listOf(entry)
        }
        assertEquals(DictionaryLookup.Found(listOf(entry)), fallback)
        assertEquals(listOf("dictionary.sgd", "english.sgd"), opened)
    }

    @Test fun `missing word is distinct from an unavailable dictionary`() {
        val opened = mutableListOf<String>()
        assertEquals(DictionaryLookup.NoEntry, OfflineDictionary.lookupWithFallback("zzz") { asset, _ ->
            opened += asset
            emptyList()
        })
        assertEquals("a readable personal dictionary is not second-guessed", listOf("dictionary.sgd"), opened)
        assertEquals(DictionaryLookup.Unavailable, OfflineDictionary.lookupWithFallback("harbor") { asset, _ ->
            throw FileNotFoundException(asset)
        })
        assertEquals(DictionaryLookup.Unavailable, OfflineDictionary.lookupWithFallback("harbor") { _, _ ->
            throw IllegalArgumentException("corrupt")
        })
    }

    @Test fun `cards for matches and single words, strip alone for unmatched phrases`() {
        assertTrue(ReaderDefinitionRules.showsCard(ReaderDefinitionState.Found("harbor", listOf(entry))))
        assertTrue(ReaderDefinitionRules.showsCard(ReaderDefinitionState.NoEntry("harbor")))
        assertTrue(ReaderDefinitionRules.showsCard(ReaderDefinitionState.Unavailable("harbor")))
        assertFalse(ReaderDefinitionRules.showsCard(ReaderDefinitionState.NoEntry("moonlit harbor")))
        assertFalse(ReaderDefinitionRules.showsCard(ReaderDefinitionState.Unavailable("moonlit harbor")))
        assertFalse(ReaderDefinitionRules.showsCard(ReaderDefinitionState.NotApplicable))
        assertFalse(ReaderDefinitionRules.showsCard(ReaderDefinitionState.Pending))
        assertEquals("No entry for “harbor”", ReaderDefinitionRules.statusText(ReaderDefinitionState.NoEntry("harbor")))
        assertEquals("Offline dictionary unavailable", ReaderDefinitionRules.statusText(ReaderDefinitionState.Unavailable("harbor")))
        assertNull(ReaderDefinitionRules.statusText(ReaderDefinitionState.Found("harbor", listOf(entry))))
    }

    @Test fun `stale results for another selection read as pending`() {
        val old = ReaderDefinitionState.Found("harbor", listOf(entry))
        assertEquals(ReaderDefinitionState.Pending, ReaderDefinitionRules.forWord(old, "lamps"))
        assertEquals(old, ReaderDefinitionRules.forWord(old, "harbor"))
        assertEquals(ReaderDefinitionState.NotApplicable, ReaderDefinitionRules.forWord(old, null))
        assertEquals(ReaderDefinitionState.Pending, ReaderDefinitionRules.forWord(ReaderDefinitionState.NotApplicable, "lamps"))
    }

    @Test fun `More appears only when the preview hides senses`() {
        assertTrue(ReaderDefinitionRules.truncated(listOf(entry)))
        assertTrue(ReaderDefinitionRules.truncated(listOf(entry.copy(definition = "one"), entry)))
        assertFalse(ReaderDefinitionRules.truncated(listOf(entry.copy(definition = "one\ntwo\nthree"))))
        assertFalse(ReaderDefinitionRules.truncated(emptyList()))
    }

    @Test fun `Wikipedia footer link only for short selections`() {
        assertTrue(ReaderDefinitionRules.showsWikipedia("harbor"))
        assertTrue(ReaderDefinitionRules.showsWikipedia("x".repeat(ReaderDefinitionRules.WIKIPEDIA_MAX_CHARS)))
        assertFalse(ReaderDefinitionRules.showsWikipedia("x".repeat(ReaderDefinitionRules.WIKIPEDIA_MAX_CHARS + 1)))
        assertFalse(ReaderDefinitionRules.showsWikipedia("   "))
    }

    @Test fun `existing browser and clipboard limits become disabled reasons`() {
        assertNull(ReaderSelectedTextActions.searchDisabledReason("harbor"))
        assertNull(ReaderSelectedTextActions.searchDisabledReason("x".repeat(ReaderSelectedTextLookup.MAX_SEARCH_CHARS)))
        assertEquals(
            "Select up to ${ReaderSelectedTextLookup.MAX_SEARCH_CHARS} characters to search",
            ReaderSelectedTextActions.searchDisabledReason("x".repeat(ReaderSelectedTextLookup.MAX_SEARCH_CHARS + 1))
        )
        assertNull(ReaderSelectedTextActions.copyDisabledReason("harbor"))
        assertNull(ReaderSelectedTextActions.copyDisabledReason("é".repeat(4), maxBytes = 8))
        assertEquals(
            "Selection too large to copy; select a shorter excerpt",
            ReaderSelectedTextActions.copyDisabledReason("é".repeat(5), maxBytes = 8)
        )
        assertEquals("Select some text first", ReaderSelectedTextActions.copyDisabledReason(""))
    }
}
