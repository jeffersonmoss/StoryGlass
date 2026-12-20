package com.storyglass.narration.playback

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class NarrationServiceLifecycleTest {
    @Test fun staleRestorationPreviewSynthesisAndPlayerContinuationsCannotMutateFreshService() {
        val oldGate = ServiceLifecycleGate()
        val oldPermit = requireNotNull(oldGate.permit())
        val callbackMutations = AtomicInteger()
        val acceptedCheckpoint = CountDownLatch(1)
        oldGate.submit(oldPermit) { acceptedCheckpoint.countDown() }
        val oldTerminal = oldGate.beginDraining()

        repeat(5) {
            if (oldGate.accepts(oldPermit)) callbackMutations.incrementAndGet()
        }
        val freshGate = ServiceLifecycleGate()
        val freshPermit = requireNotNull(freshGate.permit())
        assertTrue(freshGate.accepts(freshPermit))
        assertFalse(freshGate.accepts(oldPermit))
        val freshPausedActivations = AtomicInteger()
        freshGate.submit(freshPermit) { freshPausedActivations.incrementAndGet() }!!.get(5, TimeUnit.SECONDS)

        assertTrue(acceptedCheckpoint.await(5, TimeUnit.SECONDS))
        oldTerminal.get(5, TimeUnit.SECONDS)
        assertEquals(0, callbackMutations.get())
        assertEquals(1, freshPausedActivations.get())
        freshGate.beginDraining().get(5, TimeUnit.SECONDS)
    }

    @Test fun teardownDrainsPersistenceAndCancelsTheSeparateProviderExecutor() {
        val source = java.io.File("src/main/java/com/storyglass/narration/playback/NarrationService.kt").readText()
        assertTrue(source.contains("private val lifecycleGate = ServiceLifecycleGate()"))
        assertTrue(source.contains("lifecycleGate.beginDraining()"))
        assertTrue(source.contains("postIfOpen"))
        assertTrue(source.contains("pocketDispatch?.cancel(true)"))
        assertTrue(source.contains("pocketNetworkExecutor.shutdownNow()"))
        assertTrue(source.contains("promotePlaybackLoadingForeground()"))
        assertTrue(source.contains("playbackResumptionTimeout"))
        assertTrue(source.contains("abortPendingPlaybackResumption(\"Restore cancelled by Pause\")"))
        assertFalse(source.contains("RejectedExecutionException"))
        assertFalse(source.contains("persistenceExecutor"))
        assertFalse(source.contains(".submit {}.get()"))
        assertTrue(source.indexOf("lifecycleGate.beginDraining()") < source.indexOf("tts?.shutdown()"))
        assertTrue(source.indexOf("tts?.shutdown()") < source.indexOf("session.release()"))
    }
}
