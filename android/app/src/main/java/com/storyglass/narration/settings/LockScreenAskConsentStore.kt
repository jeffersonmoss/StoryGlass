package com.storyglass.narration.settings

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class LockScreenAskConsentStore(context: Context) {
    private val file = File(context.noBackupFilesDir, FILE_NAME)
    fun accepted(): Boolean = runCatching { file.readText(Charsets.US_ASCII) == "$VERSION:accepted" }.getOrDefault(false)
    fun write(accepted: Boolean): Boolean = runCatching {
        val partial = File(file.parentFile, ".${file.name}.partial")
        partial.writeText("$VERSION:${if (accepted) "accepted" else "declined"}", Charsets.US_ASCII)
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    }.getOrDefault(false)
    companion object {
        const val VERSION = "pocket-ask-consent-v3"
        const val FILE_NAME = "pocket-ask-consent-v3.txt"
        const val DISCLOSURE = "Pocket Ask starts from the Ask control in the unlocked StoryGlass app; lock-screen and headset media buttons control narration only. When Pocket Ask is on, Ask starts one bounded Android voice capture. StoryGlass prefers a connected Bluetooth headset microphone, but Android may use the phone microphone if that route is unavailable. It prefers on-device recognition; Android's default recognizer may use a network service when on-device recognition is unavailable. A second tap stops and submits. StoryGlass sends the normalized question, selected built-in model, up to six normalized exchanges, fixed instructions, and spoiler-safe facts frozen at the confirmed spoken word to the selected OpenRouter or Gemini route. The microphone never restarts automatically. Optional answer speech uses an installed Android voice."
    }
}
