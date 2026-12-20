package com.storyglass.narration.playback.imported

enum class SynthesisStage {
    IDLE,
    DISPATCH_ACCEPTED,
    STARTED,
    DONE,
    ERROR,
    STALE_REJECTED,
    FILE_READY,
    PLAYER_READY
}

class SynthesisStageMonitor private constructor() {
    private val stages = ArrayDeque(listOf(SynthesisStage.IDLE))

    @Synchronized fun transition(stage: SynthesisStage) {
        if (stages.size == 128) stages.removeFirst()
        stages.addLast(stage)
    }

    @Synchronized fun snapshot(): List<SynthesisStage> = stages.toList()

    @Synchronized fun reset() {
        stages.clear()
        stages += SynthesisStage.IDLE
    }

    companion object {
        val process = SynthesisStageMonitor()
    }
}
