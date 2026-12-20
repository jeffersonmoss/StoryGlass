package com.storyglass.narration.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class ControllerAccessTest {
    @Test fun onlyAppIdentityGetsReaderAndMicrophoneCommands() {
        assertEquals(ControllerAccess.READER, ControllerAccess.forCaller(10123, 10123, false))
        assertEquals(ControllerAccess.TRANSPORT, ControllerAccess.forCaller(10123, 1000, true))
        assertEquals(ControllerAccess.DENIED, ControllerAccess.forCaller(10123, 10124, false))
        assertEquals(ControllerAccess.DENIED, ControllerAccess.forCaller(10123, -1, false))
        assertEquals(ControllerAccess.DENIED, ControllerAccess.forCaller(-1, -1, false))
    }
}
