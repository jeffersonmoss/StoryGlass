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
}
