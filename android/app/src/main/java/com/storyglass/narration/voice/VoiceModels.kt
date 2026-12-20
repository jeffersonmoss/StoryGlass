package com.storyglass.narration.voice

import java.security.MessageDigest
import java.util.Locale

data class InstalledVoiceIdentity(
    val enginePackage: String,
    val voiceName: String,
    val localeTag: String
) {
    init {
        require(enginePackage.isNotBlank() && voiceName.isNotBlank())
        require(Locale.forLanguageTag(localeTag).language.isNotBlank())
    }
    val stableKey: String get() = listOf(enginePackage, voiceName, localeTag).joinToString("\n")
    val digest: String get() = MessageDigest.getInstance("SHA-256").digest(stableKey.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

data class InstalledVoiceDescriptor(
    val identity: InstalledVoiceIdentity,
    val displayName: String,
    val quality: Int,
    val latency: Int
)

sealed interface VoiceSelectionResult {
    data class Accepted(val identity: InstalledVoiceIdentity, val confirmedOffset: Int) : VoiceSelectionResult
    data class Unavailable(val message: String = "Selected installed voice is unavailable") : VoiceSelectionResult
}

object VoicePreview {
    const val GENERATED_PHRASE = "The rain had stopped, but the old house still whispered in the wind. Then, without warning, the door opened."
}

data class InstalledVoiceRoles(
    val primary: InstalledVoiceIdentity,
    val likedBackup: InstalledVoiceIdentity
)

object VoiceRoleContract {
    const val PRIMARY_NAME = "bn-in-x-bnc-local"
    const val PRIMARY_LOCALE = "bn-IN"
    const val LIKED_BACKUP_NAME = "en-us-x-tpc-local"
    const val LIKED_BACKUP_LOCALE = "en-US"

    fun eligible(voices: List<InstalledVoiceDescriptor>): InstalledVoiceRoles? {
        val primary = voices.singleOrNull {
            it.identity.voiceName == PRIMARY_NAME && it.identity.localeTag.equals(PRIMARY_LOCALE, ignoreCase = true)
        }?.identity ?: return null
        val backup = voices.singleOrNull {
            it.identity.voiceName == LIKED_BACKUP_NAME && it.identity.localeTag.equals(LIKED_BACKUP_LOCALE, ignoreCase = true)
        }?.identity ?: return null
        return InstalledVoiceRoles(primary, backup).takeIf { primary.enginePackage == backup.enginePackage }
    }
}
