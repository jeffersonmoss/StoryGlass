package com.storyglass.narration.instructions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSelectionInstructionsTest {
    @Test fun `text selection instructions describe available actions and browser fallback`() {
        val section = InstructionsContent.sections.single { it.title == "Text selection" }

        listOf(
            "Long-press a word",
            "drag the handles",
            "Copy",
            "selected plain text",
            "Narrate",
            "selection's start",
            "Web", "Wikipedia",
            "search the selected text",
            "Chrome is preferred",
            "default browser",
            "offline definition", "stressed syllable"
        ).forEach { phrase -> assertTrue("Missing: $phrase", section.body.contains(phrase, ignoreCase = true)) }
        assertEquals("Text selection", section.title)
    }
}
