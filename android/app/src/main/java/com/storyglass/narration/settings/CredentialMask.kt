package com.storyglass.narration.settings

object CredentialMask {
    const val MIN_LENGTH = 12
    fun identify(secret: CharArray): String {
        require(secret.size >= MIN_LENGTH) { "Credential must contain at least 12 characters" }
        return "${secret.concatToString(0, 4)}${"•".repeat(secret.size - 8)}${secret.concatToString(secret.size - 4, secret.size)}"
    }
}

inline fun <T> CharArray.useWiped(block: (CharArray) -> T): T = try { block(this) } finally { fill('\u0000') }
