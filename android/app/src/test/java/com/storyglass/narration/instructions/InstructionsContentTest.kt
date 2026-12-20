package com.storyglass.narration.instructions

import org.junit.Assert.*
import org.junit.Test

class InstructionsContentTest {
    @Test fun inAppAskInstructionsDescribeSubmittingAQuestionWithASavedKey() {
        val ask = InstructionsContent.sections.single { it.title == "Questions and privacy" }.body
        assertTrue(ask.contains("saved key for your selected provider"))
        assertTrue(ask.contains("when you submit a question"))
        assertTrue(ask.contains("beginning through the confirmed current location"))
        assertFalse(ask.contains("consent", ignoreCase = true))
    }

    @Test fun `instructions cover required truth boundaries`() {
        val text = InstructionsContent.sections.joinToString(" ") { "${it.title} ${it.body}" }
        listOf("Play", "Pause", "previous sentence", "swipe left", "Tap once to select", "double-tap to open", "0.05x", "lock-screen", "Book import", "bookmarks", "complete session history", "privacy", "first and last four", "OpenRouter", "Gemini", "unsupported", "Built-in", "Custom models", "fixed HTTPS").forEach { assertTrue("Missing $it", text.contains(it, ignoreCase = true)) }
        assertTrue(text.contains("never estimates", true)); assertTrue(text.contains("do not route", true))
        listOf("spoiler filtering", "Spoilers on", "RemoteInput remains a separate", "prefers on-device").forEach { assertTrue("Missing $it", text.contains(it, true)) }
        listOf("Durable lock-screen Ask options", "saved key for your selected provider", "microphone permission").forEach { assertTrue("Missing $it", text.contains(it, true)) }
        listOf("normalized question", "up to six prior normalized exchanges", "spoiler-safe facts", "beginning through the confirmed current location", "speech recognizer handles microphone audio", "one provider attempt", "no cross-model fallback").forEach { assertTrue("Missing $it", text.contains(it, true)) }
        listOf("Browsing preserves your listening position", "Tap a position to go there", "including books at 100%",
            "Back skips 25 words backward", "Forward skips 20 words forward",
            "A short volume press still changes the volume", "unlocked app",
            "system document picker", "does not retain", "private no-backup", "complete .cb package",
            "offline definition", "Double-tap the text to pause and open Ask").forEach {
            assertTrue("Missing $it", text.contains(it, true))
        }
        assertFalse(text.contains("Rewind 10s", true))
    }
}
