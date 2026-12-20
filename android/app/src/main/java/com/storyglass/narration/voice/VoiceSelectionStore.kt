package com.storyglass.narration.voice

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class VoiceSelectionStore(context: Context) {
    private val file = File(context.noBackupFilesDir, "installed-voice-selection-v1.bin")
    private val rolesFile = File(context.noBackupFilesDir, "installed-voice-roles-v1.bin")

    fun load(): InstalledVoiceIdentity? = runCatching {
        DataInputStream(file.inputStream().buffered()).use {
            require(it.readInt() == VERSION)
            InstalledVoiceIdentity(it.readUTF(), it.readUTF(), it.readUTF())
        }
    }.getOrNull()

    fun saveAccepted(identity: InstalledVoiceIdentity) {
        val temporary = File(file.parentFile, ".${file.name}.partial")
        DataOutputStream(temporary.outputStream().buffered()).use {
            it.writeInt(VERSION); it.writeUTF(identity.enginePackage); it.writeUTF(identity.voiceName); it.writeUTF(identity.localeTag)
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun loadRoles(): InstalledVoiceRoles? = runCatching {
        DataInputStream(rolesFile.inputStream().buffered()).use {
            require(it.readInt() == ROLE_VERSION)
            InstalledVoiceRoles(
                InstalledVoiceIdentity(it.readUTF(), it.readUTF(), it.readUTF()),
                InstalledVoiceIdentity(it.readUTF(), it.readUTF(), it.readUTF())
            )
        }
    }.getOrNull()

    fun saveRoles(roles: InstalledVoiceRoles) {
        val temporary = File(rolesFile.parentFile, ".${rolesFile.name}.partial")
        DataOutputStream(temporary.outputStream().buffered()).use {
            it.writeInt(ROLE_VERSION)
            listOf(roles.primary, roles.likedBackup).forEach {
                identity -> it.writeUTF(identity.enginePackage); it.writeUTF(identity.voiceName); it.writeUTF(identity.localeTag)
            }
        }
        Files.move(temporary.toPath(), rolesFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun clear() { file.delete(); rolesFile.delete() }
    fun isPrivate(context: Context) = file.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator)
    companion object { const val VERSION = 1; const val ROLE_VERSION = 1 }
}
