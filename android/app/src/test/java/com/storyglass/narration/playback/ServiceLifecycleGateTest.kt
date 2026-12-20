package com.storyglass.narration.playback

import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ServiceLifecycleGateTest {
    @Test fun acceptedWorkDrainsFifoBeforeTerminalClosesAndNewWorkIsRejected() {
        val gate = ServiceLifecycleGate()
        val permit = requireNotNull(gate.permit())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val order = mutableListOf<Int>()
        gate.submit(permit) { entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); order += 1 }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        gate.submit(permit) { order += 2 }
        val terminal = gate.beginDraining()
        assertEquals(ServiceLifecycleGate.State.DRAINING, gate.state())
        assertNull(gate.permit())
        assertNull(gate.submit(permit) { order += 99 })
        release.countDown()
        terminal.get(5, TimeUnit.SECONDS)
        assertEquals(listOf(1, 2), order)
        assertEquals(ServiceLifecycleGate.State.CLOSED, gate.state())
    }

    @Test fun permitOwnerCannotCrossServiceInstances() {
        val oldGate = ServiceLifecycleGate()
        val oldPermit = requireNotNull(oldGate.permit())
        val terminal = oldGate.beginDraining()
        val freshGate = ServiceLifecycleGate()
        assertFalse(freshGate.accepts(oldPermit))
        assertNull(freshGate.submit(oldPermit) { fail("foreign work") })
        assertNotNull(freshGate.permit())
        terminal.get(5, TimeUnit.SECONDS)
        freshGate.beginDraining().get(5, TimeUnit.SECONDS)
    }

    @Test fun executorRejectionWhileOpenRemainsVisible() {
        val executor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
        val gate = ServiceLifecycleGate(executor)
        val permit = requireNotNull(gate.permit())
        executor.shutdown()
        assertThrows(RejectedExecutionException::class.java) { gate.submit(permit) { Unit } }
        assertEquals(ServiceLifecycleGate.State.OPEN, gate.state())
    }
}
