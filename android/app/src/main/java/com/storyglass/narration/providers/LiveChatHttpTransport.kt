package com.storyglass.narration.providers

import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.models.ValidatedModelRoute
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

data class LiveChatPostRequest(
    val endpoint: String,
    val credentialHeader: String,
    val credentialPrefix: String,
    val body: ByteArray
)

data class LiveChatPostResponse(val status: Int, val body: ByteArray, val retryAfterSeconds: Int? = null)

interface LiveChatConnection {
    suspend fun post(request: LiveChatPostRequest, credential: CharArray): LiveChatPostResponse
    fun cancel()
}

fun interface LiveCredentialSource { fun read(provider: Provider): CharArray }

object LiveChatWireContract {
    const val OPENROUTER_ENDPOINT = "https://openrouter.ai/api/v1/chat/completions"
    const val DEEPSEEK_ENDPOINT = "https://api.deepseek.com/chat/completions"
    const val GEMINI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent"
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 60_000
    const val OVERALL_TIMEOUT_MS = 75_000L
    const val MAX_REQUEST_BYTES = 8 * 1024 * 1024
    const val MAX_SUCCESS_BYTES = 1024 * 1024
    const val MAX_ERROR_BYTES = 32 * 1024

    fun openRouter(request: ProviderReadyRequest, route: ValidatedModelRoute): LiveChatPostRequest {
        require(route.provider == Provider.OPENROUTER)
        require(route.publicId == "${BuiltInModels.OPENROUTER_FLASH}:nitro") { "Live OpenRouter is built-in only" }
        return post(OPENROUTER_ENDPOINT, "Authorization", "Bearer ", OpenRouterChatCodec.encode(request, route))
    }

    fun gemini(request: ProviderReadyRequest, route: ValidatedModelRoute): LiveChatPostRequest {
        require(route.provider == Provider.GEMINI)
        require(route.publicId == "gemini-3.5-flash-lite") { "Live Gemini is built-in only" }
        return post(GEMINI_ENDPOINT, "x-goog-api-key", "", GeminiChatCodec.encode(request, route))
    }

    fun deepSeek(request: ProviderReadyRequest, route: ValidatedModelRoute): LiveChatPostRequest {
        require(route.provider == Provider.DEEPSEEK && route.publicId == BuiltInModels.DIRECT_FLASH)
        return post(DEEPSEEK_ENDPOINT, "Authorization", "Bearer ", DeepSeekChatCodec.encode(request, route))
    }

    private fun post(endpoint: String, header: String, prefix: String, body: String): LiveChatPostRequest {
        val bytes = body.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) throw ProviderPipelineException(ProviderFailureKind.REJECTED)
        if (bytes.size > MAX_REQUEST_BYTES) throw ProviderPipelineException(
            ProviderFailureKind.CONTEXT_TOO_LARGE,
            userMessage = "All book text through this location is too large to send safely. Move to an earlier location, or use Copy Book Text with a larger-context model."
        )
        return LiveChatPostRequest(endpoint, header, prefix, bytes)
    }
}

class LiveChatHttpTransport(
    private val connections: () -> LiveChatConnection,
    private val credentials: LiveCredentialSource
) : ChatTransport {
    override suspend fun send(request: ProviderReadyRequest, route: ValidatedModelRoute): ProviderWireResponse {
        val post = when (route.provider) {
            Provider.OPENROUTER -> LiveChatWireContract.openRouter(request, route)
            Provider.DEEPSEEK -> LiveChatWireContract.deepSeek(request, route)
            Provider.GEMINI -> {
                if (!LiveChatActivation.DIRECT_GEMINI_ANDROID_ENABLED) {
                    throw ProviderPipelineException(ProviderFailureKind.UNAVAILABLE)
                }
                LiveChatWireContract.gemini(request, route)
            }
        }
        val credential = try {
            credentials.read(route.provider)
        } catch (_: Throwable) {
            throw ProviderPipelineException(ProviderFailureKind.AUTHENTICATION)
        }
        if (credential.isEmpty()) throw ProviderPipelineException(ProviderFailureKind.AUTHENTICATION)
        val connection = connections()
        return try {
            val response = withTimeout(LiveChatWireContract.OVERALL_TIMEOUT_MS) { connection.post(post, credential) }
            if (response.status !in 200..299 && response.body.size > LiveChatWireContract.MAX_ERROR_BYTES) {
                throw ProviderPipelineException(ProviderFailureKind.TOO_LARGE)
            }
            when {
                response.status in 200..299 -> {
                    if (response.body.size > LiveChatWireContract.MAX_SUCCESS_BYTES) throw ProviderPipelineException(ProviderFailureKind.TOO_LARGE)
                    ProviderWireResponse(response.status, response.body.toString(Charsets.UTF_8))
                }
                response.status == 401 || response.status == 403 -> throw ProviderPipelineException(ProviderFailureKind.AUTHENTICATION)
                response.status == 429 -> throw ProviderPipelineException(ProviderFailureKind.RATE_LIMITED, response.retryAfterSeconds)
                response.isContextLimitRejection() -> throw ProviderPipelineException(
                    ProviderFailureKind.CONTEXT_TOO_LARGE,
                    userMessage = "All book text through this location exceeds the selected model's context window. Move to an earlier location, or use Copy Book Text with a larger-context model."
                )
                response.status in 300..399 -> throw ProviderPipelineException(ProviderFailureKind.REJECTED)
                response.status >= 500 -> throw ProviderPipelineException(ProviderFailureKind.SERVER)
                else -> throw ProviderPipelineException(ProviderFailureKind.REJECTED)
            }
        } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
            connection.cancel()
            throw ProviderPipelineException(ProviderFailureKind.TIMEOUT)
        } catch (failure: CancellationException) {
            connection.cancel()
            throw ProviderPipelineException(ProviderFailureKind.CANCELLED)
        } finally {
            credential.fill('\u0000')
        }
    }
}

private fun LiveChatPostResponse.isContextLimitRejection(): Boolean {
    if (status == 413) return true
    if (status != 400 || body.isEmpty()) return false
    val normalized = body.toString(Charsets.UTF_8).lowercase()
    val namesTokens = normalized.contains("token") || normalized.contains("context")
    val namesLimit = normalized.contains("limit") || normalized.contains("maximum") ||
        normalized.contains("too long") || normalized.contains("too large") || normalized.contains("exceed")
    return namesTokens && namesLimit
}

class BoundedLiveChatConnection : LiveChatConnection {
    private val active = AtomicReference<HttpURLConnection?>(null)

    override suspend fun post(request: LiveChatPostRequest, credential: CharArray): LiveChatPostResponse =
        suspendCancellableCoroutine { continuation ->
            val worker = thread(start = false, isDaemon = true, name = "storyglass-live-post") {
                try {
                    val connection = (URL(request.endpoint).openConnection() as HttpURLConnection).also(active::set)
                    connection.requestMethod = "POST"
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = LiveChatWireContract.CONNECT_TIMEOUT_MS
                    connection.readTimeout = LiveChatWireContract.READ_TIMEOUT_MS
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setRequestProperty(request.credentialHeader, request.credentialPrefix + credential.concatToString())
                    connection.setFixedLengthStreamingMode(request.body.size)
                    connection.outputStream.use { it.write(request.body) }
                    val status = connection.responseCode
                    val limit = if (status in 200..299) LiveChatWireContract.MAX_SUCCESS_BYTES else LiveChatWireContract.MAX_ERROR_BYTES
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.use { it.readProviderBody(limit) } ?: byteArrayOf()
                    val delay = connection.getHeaderField("Retry-After")?.toIntOrNull()?.takeIf { it in 0..86_400 }
                    if (continuation.isActive) continuation.resume(LiveChatPostResponse(status, body, delay))
                } catch (failure: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                } finally {
                    active.getAndSet(null)?.disconnect()
                }
            }
            continuation.invokeOnCancellation { cancel(); worker.interrupt() }
            worker.start()
        }

    override fun cancel() { active.getAndSet(null)?.disconnect() }
}

/** Cap both model answers and metadata, even for a chunked or compressed response. */
internal fun java.io.InputStream.readProviderBody(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (output.size() + count > limit) throw ProviderPipelineException(ProviderFailureKind.TOO_LARGE)
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
