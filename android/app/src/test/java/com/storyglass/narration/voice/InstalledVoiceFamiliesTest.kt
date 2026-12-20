package com.storyglass.narration.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledVoiceFamiliesTest {
    private val engine = "com.google.android.tts"

    @Test fun `private voice codes become representative families with siblings`() {
        val voices = listOf(
            voice("en-us-x-tpc-local", "en-US"),
            voice("en-gb-x-tpf-local", "en-GB"),
            voice("bn-in-x-bnc-local", "bn-IN"),
            voice("en-us-x-iol-local", "en-US"),
            voice("en-us-x-iom-local", "en-US")
        )

        val families = InstalledVoiceFamilies.from(voices, voices[1])

        assertEquals(listOf("TP family", "BN family", "IO family"), families.map { it.label })
        assertEquals(voices[1], families.first().representative)
        assertEquals(setOf(voices[0], voices[1]), families.first().members.toSet())
        assertEquals(setOf(voices[3], voices[4]), families.last().members.toSet())
    }

    @Test fun `selected voice family and selected sibling are promoted`() {
        val selected = voice("en-gb-x-iom-local", "en-GB")
        val families = InstalledVoiceFamilies.from(
            listOf(voice("en-us-x-tpc-local", "en-US"), voice("en-us-x-iol-local", "en-US"), selected),
            selected
        )

        assertEquals("IO family", families.first().label)
        assertEquals(selected, families.first().representative)
        assertTrue(InstalledVoiceFamilies.displayName(selected).contains(selected.voiceName))
    }

    @Test fun `unknown names remain deterministic singleton families`() {
        val identity = voice("plain_voice_1-local", "en-US")
        val family = InstalledVoiceFamilies.from(listOf(identity, identity), null).single()

        assertEquals(listOf(identity), family.members)
        assertEquals(identity, family.representative)
    }

    private fun voice(name: String, locale: String) = InstalledVoiceIdentity(engine, name, locale)
}
