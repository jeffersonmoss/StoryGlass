package com.storyglass.narration.playback.imported

import com.storyglass.narration.playback.HeadsetSkipPolicy

data class CanonicalEngineIdentity(
    val bookId: String,
    val editionId: String,
    val canonicalSha256: String,
    val sourceKind: String
)

interface CanonicalNarrationEngine {
    val identity: CanonicalEngineIdentity
    fun canSeekToCanonical(canonicalOffset: Int): Boolean = true
    fun load(targetCanonicalOffset: Int, playAfterSeek: Boolean = false)
    fun snapshot(): ImportedPlaybackSnapshot
    fun skip(step: HeadsetSkipPolicy, targetOffset: Int?)
    fun onPlaybackStateChanged(state: Int)
    fun onMediaItemTransition(reason: Int)
    fun onPositionDiscontinuity(reason: Int): ImportedPlaybackSnapshot
    /** Clears any paused canonical target before a genuine external media seek. */
    fun prepareExternalSeek() = Unit
    /** A delayed synthesis/READY callback is not permission to undo a pause. */
    fun cancelPendingPlay() = Unit
    fun pendingPlayRequested(): Boolean = false
    fun destroy()

    companion object {
        const val SOURCE_GENERATED_TTS = "GENERATED_TTS"
        const val SOURCE_ATTACHED_AUDIOBOOK = "ATTACHED_AUDIOBOOK"
    }
}
