package com.storyglass.narration.voice

interface InstalledVoiceBackend {
    fun confirmedOffsetAndPause(): Int
    fun accept(identity: InstalledVoiceIdentity): Boolean
    fun rebuildPausedAt(confirmedOffset: Int)
    fun previewGenerated(identity: InstalledVoiceIdentity?, phrase: String, completion: () -> Unit): Boolean
}

class VoiceCoordinator(private val store: VoiceSelectionStore, private val backend: InstalledVoiceBackend) {
    fun select(identity: InstalledVoiceIdentity): VoiceSelectionResult {
        val offset = backend.confirmedOffsetAndPause()
        if (!backend.accept(identity)) {
            backend.rebuildPausedAt(offset)
            return VoiceSelectionResult.Unavailable()
        }
        store.saveAccepted(identity)
        backend.rebuildPausedAt(offset)
        return VoiceSelectionResult.Accepted(identity, offset)
    }

    fun preview(identity: InstalledVoiceIdentity? = null): Boolean {
        val offset = backend.confirmedOffsetAndPause()
        return backend.previewGenerated(identity, VoicePreview.GENERATED_PHRASE) { backend.rebuildPausedAt(offset) }
            .also { if (!it) backend.rebuildPausedAt(offset) }
    }
}
