package com.storyglass.narration.chat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

class PendingAskStore internal constructor(private val directory: File, private val keySource: () -> SecretKey) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "pending_lock_screen_asks"), { androidKey() })

    fun create(envelope: PendingAskEnvelope) {
        require(envelope.state == PendingAskState.READY)
        directory.mkdirs()
        val target = file(envelope.jobId)
        require(!target.exists())
        write(target, envelope)
    }

    fun load(jobId: String): PendingAskEnvelope? = file(jobId).takeIf(File::isFile)?.let { decode(decrypt(it.readBytes())) }

    @Synchronized fun transition(jobId: String, expected: PendingAskState, next: PendingAskState): PendingAskEnvelope? {
        require(next in allowed(expected))
        val current = load(jobId) ?: return null
        if (current.state != expected) return null
        return current.copy(state = next).also { write(file(jobId), it) }
    }

    fun delete(jobId: String): Boolean = file(jobId).delete()

    private fun write(target: File, envelope: PendingAskEnvelope) {
        directory.mkdirs()
        val partial = File(directory, ".${target.name}.partial")
        partial.writeBytes(encrypt(encode(envelope)))
        Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun file(jobId: String): File {
        require(jobId.matches(Regex("[0-9a-f]{32}")))
        return File(directory, "$jobId.ask")
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySource())
        val encrypted = cipher.doFinal(plain)
        return ByteBuffer.allocate(4 + cipher.iv.size + encrypted.size).putInt(cipher.iv.size).put(cipher.iv).put(encrypted).array()
    }

    private fun decrypt(bytes: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(bytes)
        val iv = ByteArray(buffer.int.also { require(it in 12..16) }).also(buffer::get)
        val encrypted = ByteArray(buffer.remaining()).also(buffer::get)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, keySource(), GCMParameterSpec(128, iv)); doFinal(encrypted)
        }
    }

    private fun encode(value: PendingAskEnvelope) = JSONObject()
        .put("job", value.jobId).put("prompt", value.prompt).put("book", value.bookId)
        .put("model", value.modelStableId).put("mode", value.spoilerMode.name)
        .put("boundary", value.capturedRevealSequence).put("offset", value.canonicalOffset)
        .put("created", value.createdAtEpochMs).put("state", value.state.name).toString().toByteArray()

    private fun decode(bytes: ByteArray): PendingAskEnvelope = JSONObject(bytes.toString(Charsets.UTF_8)).let {
        PendingAskEnvelope(it.getString("job"), it.getString("prompt"), it.getString("book"), it.getString("model"),
            SpoilerMode.valueOf(it.getString("mode")), it.getInt("boundary"), it.getInt("offset"), it.getLong("created"),
            PendingAskState.valueOf(it.getString("state")))
    }

    private fun allowed(state: PendingAskState): Set<PendingAskState> = when (state) {
        PendingAskState.READY -> setOf(PendingAskState.DISPATCHING, PendingAskState.FINAL_FAILURE, PendingAskState.CANCELLED)
        PendingAskState.DISPATCHING -> setOf(PendingAskState.SUCCEEDED, PendingAskState.FINAL_FAILURE, PendingAskState.CANCELLED, PendingAskState.INDETERMINATE)
        else -> emptySet()
    }

    companion object {
        private const val ALIAS = "storyglass.pending-lock-screen-ask.v1"
        private fun androidKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
            }.generateKey()
        }
    }
}
