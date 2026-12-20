package com.storyglass.narration.playback

import com.storyglass.narration.playback.imported.CanonicalNarrationEngine

object PlaybackCompletionPolicy {
    fun endsReadingSession(sourceKind: String?, confirmedOffset: Int, canonicalLength: Int): Boolean =
        sourceKind == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK ||
            (canonicalLength > 0 && confirmedOffset >= canonicalLength - 1)
}
