package com.storyglass.narration.voice

import androidx.media3.session.SessionCommand

object VoiceCommands {
    const val LIST = "storyglass.voice.LIST"
    const val SELECT = "storyglass.voice.SELECT"
    const val PREVIEW = "storyglass.voice.PREVIEW"
    const val ENGINE = "engine"
    const val NAME = "name"
    const val LOCALE = "locale"
    const val VOICES = "voices"
    const val SELECTED = "selected"
    const val MESSAGE = "message"
    val list = SessionCommand(LIST, android.os.Bundle.EMPTY)
    val select = SessionCommand(SELECT, android.os.Bundle.EMPTY)
    val preview = SessionCommand(PREVIEW, android.os.Bundle.EMPTY)
}
