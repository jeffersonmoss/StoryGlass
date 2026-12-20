package com.storyglass.narration.playback.imported

import java.io.Closeable
import java.io.File
import java.io.IOException
import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Streams one bounded request through the local StoryGlass proxy.
 * The Speechify credential intentionally never crosses this boundary.
 */
class SpeechifyStreamClient(
    private val apiKey: () -> String? = { null },
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "storyglass-speechify").apply { isDaemon = true }
    }
) : Closeable {
    data class Result(val file: File?, val error: Kind? = null) {
        enum class Kind { UNAVAILABLE, REJECTED, INVALID_AUDIO, TOO_LARGE, CANCELLED }
    }

    fun isConfigured(): Boolean = !apiKey()?.trim().isNullOrBlank()

    fun synthesize(text: String, destination: File, callback: (Result) -> Unit): Future<*> {
        require(text.isNotBlank() && text.length <= MAX_INPUT_CHARS)
        return executor.submit {
            var connection: HttpURLConnection? = null
            var result = Result(null, Result.Kind.UNAVAILABLE)
            try {
                val key = apiKey()?.trim().orEmpty()
                if (key.isBlank()) throw MissingCredentialException()
                val body = requestBody(text)
                connection = (URL(endpoint).openConnection() as HttpURLConnection).also {
                    it.requestMethod = "POST"
                    it.connectTimeout = CONNECT_TIMEOUT_MS
                    it.readTimeout = READ_TIMEOUT_MS
                    it.doOutput = true
                    it.setRequestProperty("Content-Type", "application/json")
                    it.setRequestProperty("Accept", "audio/mpeg")
                    it.setRequestProperty("Authorization", "Bearer $key")
                    it.setFixedLengthStreamingMode(body.size)
                }
                connection.outputStream.use { it.write(body) }
                val status = connection.responseCode
                if (status !in 200..299) {
                    result = Result(null, if (status in 400..499) Result.Kind.REJECTED else Result.Kind.UNAVAILABLE)
                } else if (!connection.contentType.orEmpty().substringBefore(';').trim().equals("audio/mpeg", true)) {
                    result = Result(null, Result.Kind.INVALID_AUDIO)
                } else {
                    destination.parentFile?.mkdirs()
                    var total = 0L
                    connection.inputStream.use { input ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(BUFFER_BYTES)
                            while (true) {
                                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                total += count
                                if (total > MAX_AUDIO_BYTES) throw AudioTooLargeException()
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    result = if (total > 0L) Result(destination) else Result(null, Result.Kind.INVALID_AUDIO)
                }
            } catch (_: AudioTooLargeException) {
                destination.delete()
                result = Result(null, Result.Kind.TOO_LARGE)
            } catch (_: InterruptedIOException) {
                destination.delete()
                result = Result(null, Result.Kind.CANCELLED)
                Thread.currentThread().interrupt()
            } catch (_: MissingCredentialException) {
                destination.delete()
                result = Result(null, Result.Kind.UNAVAILABLE)
            } catch (_: IOException) {
                destination.delete()
                result = Result(null, if (Thread.currentThread().isInterrupted) Result.Kind.CANCELLED else Result.Kind.UNAVAILABLE)
            } finally {
                connection?.disconnect()
                callback(result)
            }
        }
    }

    override fun close() {
        executor.shutdownNow()
    }

    private fun requestBody(text: String): ByteArray =
        "{\"input\":${jsonString(text)},\"voice_id\":\"$DEFAULT_VOICE_ID\",\"model\":\"$DEFAULT_MODEL\"}"
            .toByteArray(StandardCharsets.UTF_8)

    private fun jsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { character ->
            when (character) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                in '\u0000'..'\u001F' -> append("\\u%04x".format(character.code))
                else -> append(character)
            }
        }
        append('"')
    }

    private class InterruptedIOException : IOException()
    private class AudioTooLargeException : IOException()
    private class MissingCredentialException : IOException()

    companion object {
        const val DEFAULT_ENDPOINT = "https://api.speechify.ai/v1/audio/stream"
        const val DEFAULT_MODEL = "simba-3.2"
        const val DEFAULT_VOICE_ID = "imogen_32"
        const val MAX_INPUT_CHARS = 20_000
        const val MAX_AUDIO_BYTES = 25L * 1024L * 1024L
        private const val BUFFER_BYTES = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val READ_TIMEOUT_MS = 120_000
    }

    constructor(context: Context, endpoint: String = DEFAULT_ENDPOINT) : this(
        apiKey = { SpeechifyCredentialStore(context.applicationContext).read() },
        endpoint = endpoint
    )
}

/** The credential is provisioned after install into this app-private, no-backup file. */
class SpeechifyCredentialStore(private val context: Context) {
    private val file: File get() = File(context.noBackupFilesDir, FILE_NAME)

    fun read(): String? = runCatching {
        file.takeIf { it.isFile && it.length() in 1..MAX_KEY_BYTES }?.readText(Charsets.UTF_8)?.trim()
    }.getOrNull()?.takeIf(String::isNotBlank)

    companion object {
        const val FILE_NAME = "speechify-api-key"
        const val MAX_KEY_BYTES = 512L
    }
}
