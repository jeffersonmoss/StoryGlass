package com.storyglass.narration.playback.progress

import androidx.media3.session.SessionCommand

object ProgressCommands {
    const val CHECKPOINT = "com.storyglass.narration.CHECKPOINT"
    const val READER_BACK = "com.storyglass.narration.READER_BACK"
    val checkpoint = SessionCommand(CHECKPOINT, android.os.Bundle.EMPTY)
    val readerBack = SessionCommand(READER_BACK, android.os.Bundle.EMPTY)
}
