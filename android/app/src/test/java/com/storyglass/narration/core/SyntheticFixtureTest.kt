package com.storyglass.narration.core

import org.junit.Assert.*
import org.junit.Test

class SyntheticFixtureTest {
    @Test fun `v2 keeps durable identity and original canonical prefix while adding multipage content`() {
        val original = listOf(
            "Morning light crossed the empty observatory. A brass pendulum marked each quiet second.",
            "Mara opened a blank field journal and drew the horizon. Beyond it, three weather balloons rose.",
            "The radio clicked once, then settled into a patient hum. Nothing in the room belonged to a book.",
            "By noon, the instruments agreed: a small summer storm would arrive before supper."
        ).joinToString("\n\n")
        assertEquals("synthetic-observatory-v1", SyntheticFixture.BOOK_ID)
        assertEquals("2", SyntheticFixture.VERSION)
        assertEquals(original, SyntheticFixture.originalPrefix)
        assertTrue(SyntheticFixture.text.startsWith(original))
        assertTrue(SyntheticFixture.paragraphs.size >= 12)
        assertTrue(SyntheticFixture.text.length >= 6_000)
        assertEquals(SyntheticFixture.paragraphs.size, SyntheticFixture.segments.size)
    }
}
