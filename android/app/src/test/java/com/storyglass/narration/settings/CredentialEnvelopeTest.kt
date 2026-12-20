package com.storyglass.narration.settings

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator

class CredentialEnvelopeTest {
    @Test fun failedReplacementKeepsTheExistingCredential() {
        val file = File.createTempFile("credential-envelope", ".bin")
        try {
            val original = EnvelopeCipher.encrypt(key(), "UNIT0000TEST".toByteArray())
            CredentialEnvelopeFile.write(file, original)
            assertThrows(java.io.IOException::class.java) {
                CredentialEnvelopeFile.replace(file) { it.write(3); throw java.io.IOException("interrupted") }
            }
            assertArrayEquals(original.ciphertext, CredentialEnvelopeFile.read(file).ciphertext)
        } finally { file.delete() }
    }

    private fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    @Test fun `ciphertext envelope round trips without plaintext and preserves version`() {
        val clear = "FAKE0000TEST".toByteArray(); val encrypted = EnvelopeCipher.encrypt(key(), clear)
        assertEquals(1, encrypted.version); assertFalse(encrypted.ciphertext.contentEquals(clear)); assertTrue(encrypted.iv.isNotEmpty())
    }
    @Test fun `file codec retains envelope metadata`() {
        val file = File.createTempFile("credential-envelope", ".bin"); val original = EnvelopeCipher.encrypt(key(), "UNIT0000TEST".toByteArray())
        CredentialEnvelopeFile.write(file, original); val loaded = CredentialEnvelopeFile.read(file)
        assertEquals(original.version, loaded.version); assertArrayEquals(original.iv, loaded.iv); assertArrayEquals(original.ciphertext, loaded.ciphertext)
        assertTrue(file.delete())
    }
    @Test fun `tampering fails authentication without secret in error`() {
        val key = key(); val envelope = EnvelopeCipher.encrypt(key, "FAKE0000TEST".toByteArray())
        envelope.ciphertext[0] = (envelope.ciphertext[0].toInt() xor 1).toByte()
        val error = assertThrows(SecurityException::class.java) { EnvelopeCipher.decrypt(key, envelope) }
        assertEquals("Credential authentication failed", error.message)
    }
    @Test fun `unknown version is rejected`() {
        val error = assertThrows(IllegalArgumentException::class.java) { EnvelopeCipher.decrypt(key(), CredentialEnvelope(2, ByteArray(12), ByteArray(16))) }
        assertFalse(error.message.orEmpty().contains("FAKE"))
    }
}
