package com.storyglass.narration.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand

object AskCommand {
    const val ACTION = "ASK_STORYGLASS"
    val command = SessionCommand(ACTION, Bundle.EMPTY)
    fun isContentFree(args: Bundle): Boolean = args.isEmpty
}
