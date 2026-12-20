package com.storyglass.narration.playback

import com.storyglass.narration.playback.imported.CanonicalNarrationEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCompletionPolicyTest {
    @Test fun attachedAudiobookEndClosesAtItsFinalCueBeforeCanonicalBackMatter() {
        assertTrue(PlaybackCompletionPolicy.endsReadingSession(
            CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK,
            confirmedOffset = 569_977,
            canonicalLength = 570_123
        ))
    }

    @Test fun generatedChunkEndDoesNotCloseBeforeCanonicalTextEnd() {
        assertFalse(PlaybackCompletionPolicy.endsReadingSession(
            CanonicalNarrationEngine.SOURCE_GENERATED_TTS,
            confirmedOffset = 569_977,
            canonicalLength = 570_123
        ))
        assertTrue(PlaybackCompletionPolicy.endsReadingSession(
            CanonicalNarrationEngine.SOURCE_GENERATED_TTS,
            confirmedOffset = 570_122,
            canonicalLength = 570_123
        ))
    }
}
