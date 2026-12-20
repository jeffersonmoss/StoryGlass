package com.storyglass.narration.settings

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class CredentialEnvelope(val version: Int, val iv: ByteArray, val ciphertext: ByteArray)

object EnvelopeCipher {
    const val VERSION = 1
    fun encrypt(key: SecretKey, clear: ByteArray): CredentialEnvelope {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return CredentialEnvelope(VERSION, cipher.iv, cipher.doFinal(clear))
    }
    fun decrypt(key: SecretKey, envelope: CredentialEnvelope): ByteArray {
        require(envelope.version == VERSION) { "Unsupported credential envelope" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, envelope.iv))
        return try { cipher.doFinal(envelope.ciphertext) } catch (_: AEADBadTagException) {
            throw SecurityException("Credential authentication failed")
        }
    }
}

object CredentialEnvelopeFile {
    fun write(file: File, envelope: CredentialEnvelope) {
        envelope.iv.size.checkedSize()
        envelope.ciphertext.size.checkedSize()
        replace(file) {
            it.writeInt(envelope.version); it.writeInt(envelope.iv.size); it.write(envelope.iv)
            it.writeInt(envelope.ciphertext.size); it.write(envelope.ciphertext)
        }
    }

    internal fun replace(file: File, writer: (DataOutputStream) -> Unit) {
        val stage = File.createTempFile(".pending-credential-", ".part", file.absoluteFile.parentFile)
        try {
            stage.outputStream().use { stream ->
                val data = DataOutputStream(stream.buffered())
                writer(data)
                data.flush()
                stream.fd.sync()
            }
            Files.move(stage.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            stage.delete()
        }
    }
    fun read(file: File): CredentialEnvelope = file.inputStream().buffered().use { raw -> DataInputStream(raw).use {
        val version = it.readInt(); val iv = ByteArray(it.readInt().checkedSize()); it.readFully(iv)
        val ciphertext = ByteArray(it.readInt().checkedSize()); it.readFully(ciphertext)
        CredentialEnvelope(version, iv, ciphertext)
    } }
    private fun Int.checkedSize(): Int = also { require(it in 1..1_048_576) { "Invalid credential envelope" } }
}
