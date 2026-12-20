package com.storyglass.narration.voice

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class InstalledVoiceCatalogTest {
    @Test fun `catalog excludes network and ranks deterministically`() {
        val voices = listOf(
            InstalledVoiceCatalog.Candidate("network", "en-US", 500, 100, true),
            InstalledVoiceCatalog.Candidate("slow", "en-US", 400, 300, false),
            InstalledVoiceCatalog.Candidate("best", "en-US", 500, 100, false),
            InstalledVoiceCatalog.Candidate("other", "fr-FR", 500, 50, false))
        val ranked = InstalledVoiceCatalog.rank("default.engine", voices, Locale.US)
        assertEquals(listOf("best", "slow", "other"), ranked.map { it.identity.voiceName })
        assertTrue(ranked.all { it.identity.enginePackage == "default.engine" })
    }

    @Test fun firstRunUsesAnOfflineVoiceWithoutRequiringSpecificNames() {
        val ranked = InstalledVoiceCatalog.rank("phone", listOf(
            InstalledVoiceCatalog.Candidate("network", "en-US", 500, 20, true),
            InstalledVoiceCatalog.Candidate("missing", "en-US", 500, 20, false, installed = false),
            InstalledVoiceCatalog.Candidate("local", "en-US", 300, 40, false)
        ))
        assertEquals("local", InstalledVoiceCatalog.selectForStartup(ranked, null, "network") { true }?.voiceName)
        assertNull(InstalledVoiceCatalog.selectForStartup(ranked, null, "missing") { false })
        assertNull(InstalledVoiceCatalog.selectForStartup(emptyList(), null, null) { fail(); false })
    }

    @Test fun readerChoicePrecedesSystemDefaultThenAvailableVoicesInRankOrder() {
        val voices = listOf("best", "system", "chosen").map {
            InstalledVoiceDescriptor(InstalledVoiceIdentity("engine", it, "en-US"), it, 1, 1)
        }
        val saved = voices.last().identity
        val tried = mutableListOf<String>()
        val selected = InstalledVoiceCatalog.selectForStartup(voices, saved, "system") {
            tried += it.voiceName
            it.voiceName == "best"
        }
        assertEquals(listOf("chosen", "system", "best"), tried)
        assertEquals(voices.first().identity, selected)
        assertEquals(saved, InstalledVoiceCatalog.selectForStartup(voices, saved, "system") { true })
        assertEquals("system", InstalledVoiceCatalog.selectForStartup(voices, null, "system") { true }?.voiceName)
        assertEquals("system", InstalledVoiceCatalog.selectForStartup(voices, saved.copy(enginePackage = "old"), "system") { true }?.voiceName)
    }
}
