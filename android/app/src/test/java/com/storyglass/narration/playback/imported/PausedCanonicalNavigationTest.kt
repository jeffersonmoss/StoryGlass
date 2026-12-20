package com.storyglass.narration.playback.imported

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PausedCanonicalNavigationTest {
    @Test fun pausedSeekRetainsExactTargetUntilPlaybackResumes() {
        val navigation = PausedCanonicalNavigation()
        navigation.navigate(987_654)
        repeat(3) { assertEquals(987_654, navigation.offsetWhilePaused(false)) }
        assertNull(navigation.offsetWhilePaused(true))
        assertNull(navigation.offsetWhilePaused(false))
        navigation.navigate(0)
        assertEquals(0, navigation.offsetWhilePaused(false))
        navigation.navigate(1_283_159)
        assertEquals(1_283_159, navigation.offsetWhilePaused(false))
        navigation.clear()
        assertNull(navigation.offsetWhilePaused(false))
    }

    @Test fun audioRoundingCannotReplacePausedCanonicalSeekWithChunkBoundary() {
        val tracker = ConfirmedImportedProgress(80)
        val chunk = ImportedChunk(0, 0, 100, "a".repeat(100))
        tracker.navigate(73)
        val paused = tracker.observe(chunk, 0, 1000, ready = true, playing = false)
        assertEquals(73, paused.confirmedCanonicalOffset)
        assertNull(paused.highlight)
        val playing = tracker.observe(chunk, 800, 1000, ready = true, playing = true)
        assertEquals(80, playing.confirmedCanonicalOffset)
        val stopped = tracker.observe(chunk, 850, 1000, ready = true, playing = false)
        assertEquals(85, stopped.confirmedCanonicalOffset)
    }
}
