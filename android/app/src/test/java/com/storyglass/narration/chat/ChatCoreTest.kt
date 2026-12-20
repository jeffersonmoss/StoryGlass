package com.storyglass.narration.chat

import com.storyglass.narration.providers.ProviderReadyRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ChatCoreTest {
    @Test fun blankProviderAnswerFailsClosed() {
        assertThrows(IllegalArgumentException::class.java) { TextNormalizer.answer("  \n ") }
    }
    @Test fun boundaryMapperUsesEditionPointsNotCanonicalOffsets() {
        val mapper = BoundaryMapper(listOf(EditionBoundary(10, 4), EditionBoundary(30, 9), EditionBoundary(80, 12)))
        assertEquals(0, mapper.revealSequenceAt(0))
        assertEquals(4, mapper.revealSequenceAt(10))
        assertEquals(4, mapper.revealSequenceAt(29))
        assertEquals(12, mapper.revealSequenceAt(999))
        assertFalse(mapper.revealSequenceAt(30) == 30)
    }

    @Test fun gateFiltersBeforeTypedPostGateRequestAndSpoilersOnIncludesAll() {
        val facts = listOf(SyntheticFact(1, "early"), SyntheticFact(8, "future"))
        val gate = SpoilerGate(facts)
        val prompt = TextNormalizer.prompt("Where is it?")
        val off = gate.build(prompt, emptyList(), SpoilerMode.OFF, 1)
        val on = gate.build(prompt, emptyList(), SpoilerMode.ON, 1)
        val received = ProviderReadyRequest.afterSpoilerGate(off)
        assertEquals(listOf("early"), received.safeContext)
        assertEquals(listOf("early", "future"), on.safeFacts.map { it.safeText })
    }

    @Test fun historyIsChronologicalAndLimitedToSixCompleteExchanges() {
        val history = (1..8).map { NormalizedExchange(NormalizedPrompt("q$it"), NormalizedAnswer("a$it")) }
        val request = SpoilerGate(emptyList()).build(NormalizedPrompt("now"), history, SpoilerMode.OFF, 0)
        assertEquals((3..8).map { "q$it" }, request.history.map { it.prompt.text })
    }

    @Test fun normalizationRemovesRawScaffoldingBeforeVisibleAnswer() {
        val prompt = TextNormalizer.prompt("  What\u0000  happened?\n")
        val answer = TextNormalizer.answer("Direct answer: A clean synthetic reply.\nentry_id=future-9\nflags: hidden\nEvidence:\nsecret future fact")
        assertEquals("What happened?", prompt.text)
        assertEquals("A clean synthetic reply.", answer.text)
        assertFalse(answer.text.contains("future"))
    }

    @Test fun previewIsWordSafeAndAtMost240UnicodeCodePoints() {
        val answer = NormalizedAnswer((1..80).joinToString(" ") { "café🙂$it" })
        val preview = AnswerPreview.from(answer)
        assertTrue(preview.endsWith("…"))
        assertTrue(preview.codePointCount(0, preview.length) <= 240)
        assertFalse(preview.dropLast(1).endsWith(" "))
    }

    @Test fun fakeVoiceIsContentFreeStateOnlyAndDefaultsIdleWhenDisabled() {
        val voice = FakeVoiceCoordinator()
        assertEquals(FakeVoiceState.IDLE, voice.onContentFreeAsk(false))
        assertEquals(FakeVoiceState.LISTENING_WITHOUT_MICROPHONE, voice.onContentFreeAsk(true))
        assertEquals(FakeVoiceState.READY_TO_SUBMIT, voice.onContentFreeAsk(true))
        assertEquals(FakeVoiceState.IDLE, voice.onContentFreeAsk(true))
    }
}
