package com.storyglass.narration.providers

import com.storyglass.narration.models.ValidatedModelRoute
import java.util.ArrayDeque

class ScriptedFakeChatTransport(responses: List<ProviderWireResponse>) : ChatTransport {
    private val scripted = ArrayDeque(responses)
    var callCount: Int = 0
        private set
    var lastRequest: ProviderReadyRequest? = null
        private set
    var lastRoute: ValidatedModelRoute? = null
        private set

    override suspend fun send(request: ProviderReadyRequest, route: ValidatedModelRoute): ProviderWireResponse {
        callCount++
        lastRequest = request
        lastRoute = route
        return scripted.pollFirst() ?: throw ProviderPipelineException(ProviderFailureKind.UNAVAILABLE)
    }
}
