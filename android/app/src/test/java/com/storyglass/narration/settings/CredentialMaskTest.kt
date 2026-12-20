package com.storyglass.narration.settings

import org.junit.Assert.*
import org.junit.Test

class CredentialMaskTest {
    @Test fun `reveals fixed four by four and masks interior`() {
        assertEquals("FAKE••••TEST", CredentialMask.identify("FAKE0000TEST".toCharArray()))
        assertEquals("UNIT••••••••LAST", CredentialMask.identify("UNIT00000000LAST".toCharArray()))
    }
    @Test fun `rejects short input`() {
        assertThrows(IllegalArgumentException::class.java) { CredentialMask.identify("TOO_SHORT00".toCharArray()) }
    }
    @Test fun `wipes mutable input`() {
        val value = "FAKE0000TEST".toCharArray(); value.useWiped { assertEquals('F', it[0]) }
        assertTrue(value.all { it == '\u0000' })
    }
}
