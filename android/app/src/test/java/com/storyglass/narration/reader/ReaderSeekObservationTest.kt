package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderSeekObservationTest {
    @Test fun `reconnecting to an existing high sequence is not a new seek`() {
        val observation = ReaderSeekObservation()
        assertFalse(observation.observe(0, false))
        assertFalse(observation.observe(87, true))
        assertFalse(observation.observe(87, true))
        assertTrue(observation.observe(88, true))
    }

    @Test fun `recreated reader preserves viewport until a later navigation`() {
        val first = ReaderSeekObservation()
        assertFalse(first.observe(5, true))
        assertTrue(first.observe(6, true))
        val recreated = ReaderSeekObservation()
        assertFalse(recreated.observe(6, true))
        assertTrue(recreated.observe(7, true))
    }

    @Test fun `a restarted source establishes its baseline before later commands`() {
        val observation = ReaderSeekObservation()
        observation.observe(7, true)
        assertFalse(observation.observe(0, false))
        assertFalse(observation.observe(0, true))
        assertTrue(observation.observe(1, true))
    }

    @Test fun `manual read ahead defers rather than consumes playback navigation`() {
        val observation = ReaderSeekObservation()
        assertFalse(observation.observe(12, true))
        assertFalse(observation.observe(13, true, navigationAllowed = false))
        assertFalse(observation.observe(14, true, navigationAllowed = false))
        assertTrue(observation.observe(14, true, navigationAllowed = true))
        assertFalse(observation.observe(14, true, navigationAllowed = true))
    }

    @Test fun `in place ready source restart ignores one unsettled startup increment`() {
        val observation = ReaderSeekObservation()
        assertFalse(observation.observe(9, true))
        assertFalse(observation.observe(0, true))
        assertFalse(observation.observe(1, true))
        assertTrue(observation.observe(2, true))
    }

    @Test fun `settled ready restart baseline preserves the next real navigation`() {
        val observation = ReaderSeekObservation()
        assertFalse(observation.observe(9, true))
        assertFalse(observation.observe(0, true))
        assertFalse(observation.observe(0, true))
        assertTrue(observation.observe(1, true))
    }
}
