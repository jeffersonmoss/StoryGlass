package com.storyglass.narration.playback.imported

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedPlaybackMathTest {
    private val chunk = ImportedChunk(0, 100, 111, "one two six")

    @Test fun seeksWaitForPositiveMediaDurationAndNonemptyText() {
        assertEquals(null, pendingSeekMillis(chunk, 105, -9223372036854775807L))
        assertEquals(null, pendingSeekMillis(chunk, 105, 0))
        assertEquals(null, pendingSeekMillis(chunk, 99, 500))
        assertTrue(runCatching { ImportedChunk(0, 100, 100, "") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(500L, pendingSeekMillis(chunk, 105, 1100))
        assertEquals(1100L, pendingSeekMillis(chunk, 111, 1100))
    }

    @Test fun synthesisDiagnosticsRetainOnlyRecentTransitions() {
        val monitor = SynthesisStageMonitor.process
        monitor.reset()
        try {
            repeat(200) { monitor.transition(SynthesisStage.STARTED) }
            monitor.transition(SynthesisStage.DONE)
            assertEquals(128, monitor.snapshot().size)
            assertEquals(SynthesisStage.DONE, monitor.snapshot().last())
        } finally { monitor.reset() }
    }

    @Test fun readyObservationsAreAuthoritativeAfterForwardAndBackwardSeek() {
        val progress = ConfirmedImportedProgress(100)
        val unknown = progress.observe(chunk, 900, 0, ready = true, playing = true)
        assertEquals(100, unknown.canonicalOffset)
        assertFalse(unknown.ready && unknown.highlight != null)
        val notReady = progress.observe(chunk, 900, 1_000, ready = false, playing = false)
        assertEquals(100, notReady.canonicalOffset)
        val forward = progress.observe(chunk, 800, 1_000, ready = true, playing = true)
        val jitterBack = progress.observe(chunk, 200, 1_000, ready = true, playing = true)
        assertTrue(forward.canonicalOffset > 100)
        assertTrue(jitterBack.canonicalOffset < forward.canonicalOffset)
        assertTrue(requireNotNull(jitterBack.highlight).start < requireNotNull(forward.highlight).start)
        val nextGeneration = progress.navigate(101)
        assertEquals(nextGeneration, progress.snapshot().generation)
        assertEquals(101, progress.snapshot().canonicalOffset)
    }

    @Test fun pausedRoundedDiscontinuityCannotReplaceExactRequestedSeek() {
        val progress = ConfirmedImportedProgress(0)
        progress.navigate(73)

        val rounded = progress.acceptAudioDiscontinuity(11, playing = false)

        assertEquals(73, rounded.canonicalOffset)
        assertEquals(73, progress.snapshot().canonicalOffset)

        progress.prepareExternalSeek()
        assertEquals(11, progress.acceptAudioDiscontinuity(11, playing = false).canonicalOffset)
    }

    @Test fun rewindCrossesChunksByKnownDurationWithinExactTarget() {
        assertEquals(RewindTarget(1, 3_000), CrossChunkRewind.target(2, 2_000, mapOf(0 to 6_000L, 1 to 11_000L, 2 to 8_000L)))
        assertEquals(RewindTarget(0, 0), CrossChunkRewind.target(1, 2_000, mapOf(0 to 5_000L, 1 to 7_000L)))
        assertEquals(RewindTarget(1, 2_000), CrossChunkRewind.target(2, 2_000, emptyMap()))
    }

    @Test fun forwardThenRepeatedBackwardCrossesChunkBoundaries() {
        val durations = mapOf(0 to 6_000L, 1 to 11_000L, 2 to 8_000L)
        val forward = CrossChunkSeek.target(1, 9_000, 10_000, 3, durations)
        assertEquals(RewindTarget(2, 8_000), forward)
        val backOnce = CrossChunkSeek.target(forward.chunkIndex, forward.positionMs, -10_000, 3, durations)
        assertEquals(RewindTarget(1, 9_000), backOnce)
        val backTwice = CrossChunkSeek.target(backOnce.chunkIndex, backOnce.positionMs, -10_000, 3, durations)
        assertEquals(RewindTarget(0, 5_000), backTwice)
    }
}
