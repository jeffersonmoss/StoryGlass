package com.storyglass.narration.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.storyglass.narration.providers.Provider
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

data class CredentialMetadata(val provider: Provider, val maskedId: String)

class CredentialStore(private val context: Context) {
    private val directory get() = context.noBackupFilesDir.resolve("provider_credentials").also { it.mkdirs() }

    fun save(provider: Provider, secret: CharArray): CredentialMetadata {
        try {
            val masked = CredentialMask.identify(secret)
            val bytes = encode(secret)
            try { CredentialEnvelopeFile.write(file(provider), EnvelopeCipher.encrypt(key(provider), bytes)) }
            finally { bytes.fill(0) }
            CredentialEnvelopeFile.replace(metadataFile(provider)) { it.write(masked.toByteArray(Charsets.UTF_8)) }
            return CredentialMetadata(provider, masked)
        } finally { secret.fill('\u0000') }
    }

    fun metadata(provider: Provider): CredentialMetadata? = metadataFile(provider).takeIf { it.isFile }
        ?.readText(Charsets.UTF_8)?.let { CredentialMetadata(provider, it) }

    fun delete(provider: Provider) {
        file(provider).delete(); metadataFile(provider).delete()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias(provider)) }
    }

    fun <T> withCredential(provider: Provider, request: (CharArray) -> T): T {
        val bytes = EnvelopeCipher.decrypt(key(provider), CredentialEnvelopeFile.read(file(provider)))
        val chars = decode(bytes)
        return try { request(chars) } finally { chars.fill('\u0000'); bytes.fill(0) }
    }

    private fun key(provider: Provider): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias(provider), null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias(provider), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    private fun alias(provider: Provider) = "storyglass.${provider.name.lowercase()}.credential.v1"
    private fun file(provider: Provider) = directory.resolve("${provider.name.lowercase()}.bin")
    private fun metadataFile(provider: Provider) = directory.resolve("${provider.name.lowercase()}.meta")
    private fun encode(chars: CharArray): ByteArray {
        val encoded = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).encode(CharBuffer.wrap(chars))
        return ByteArray(encoded.remaining()).also { encoded.get(it); if (encoded.hasArray()) encoded.array().fill(0) }
    }
    private fun decode(bytes: ByteArray): CharArray {
        val decoded = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
        return CharArray(decoded.remaining()).also { decoded.get(it); if (decoded.hasArray()) decoded.array().fill('\u0000') }
    }
}
