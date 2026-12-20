package com.storyglass.narration.playback

/** Only this app can open books, start Ask, or change the reader's voice and output. */
internal enum class ControllerAccess {
    READER, TRANSPORT, DENIED;

    companion object {
        fun forCaller(appUid: Int, callerUid: Int, mediaTrusted: Boolean): ControllerAccess = when {
            appUid > 0 && callerUid == appUid -> READER
            mediaTrusted -> TRANSPORT
            else -> DENIED
        }
    }
}
