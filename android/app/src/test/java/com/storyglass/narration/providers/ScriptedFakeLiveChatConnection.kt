package com.storyglass.narration.providers

import java.util.ArrayDeque

class ScriptedFakeLiveChatConnection(responses: List<LiveChatPostResponse>) : LiveChatConnection {
    private val scripted = ArrayDeque(responses)
    var callCount = 0
        private set
    var cancelled = false
        private set
    var lastRequest: LiveChatPostRequest? = null
        private set
    var receivedNonEmptyCredential = false
        private set

    override suspend fun post(request: LiveChatPostRequest, credential: CharArray): LiveChatPostResponse {
        callCount++
        lastRequest = request
        receivedNonEmptyCredential = credential.isNotEmpty()
        return scripted.pollFirst() ?: throw ProviderPipelineException(ProviderFailureKind.UNAVAILABLE)
    }

    override fun cancel() { cancelled = true }
}
