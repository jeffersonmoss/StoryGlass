package com.storyglass.narration.providers

import android.content.Context
import com.storyglass.narration.chat.ChatPreferences
import com.storyglass.narration.settings.CredentialStore
import com.storyglass.narration.settings.LockScreenAskConsentStore

object LiveChatRuntimeFactory {
    fun inApp(context: Context): ChatTransportRouter {
        val live = liveTransport(context)
        return router { live }
    }

    internal fun router(
        directDeepSeek: Boolean = true, transport: (Provider) -> ChatTransport
    ): ChatTransportRouter {
        if (!LiveChatActivation.ENABLED) return ChatTransportRouter()
        val routes = mutableMapOf<Provider, ChatTransport>()
        routes[Provider.OPENROUTER] = transport(Provider.OPENROUTER)
        if (LiveChatActivation.DIRECT_GEMINI_ANDROID_ENABLED) {
            routes[Provider.GEMINI] = transport(Provider.GEMINI)
        }
        if (directDeepSeek) {
            routes[Provider.DEEPSEEK] = transport(Provider.DEEPSEEK)
        }
        return ChatTransportRouter(routes)
    }
}

private fun liveTransport(context: Context): LiveChatHttpTransport {
    val credentials = CredentialStore(context)
    val source = LiveCredentialSource { provider -> credentials.withCredential(provider) { it.copyOf() } }
    return LiveChatHttpTransport(::BoundedLiveChatConnection, source)
}

/** The narrow Pocket disclosure excludes optional reader-context transmission. */
object PocketAskRuntimeFactory {
    fun narrow(context: Context): ChatTransportRouter {
        val live = liveTransport(context)
        return router(context) { live }
    }

    internal fun router(context: Context, transport: (Provider) -> ChatTransport): ChatTransportRouter {
        val preferences = ChatPreferences(context)
        val consent = LockScreenAskConsentStore(context)
        return LiveChatRuntimeFactory.router(directDeepSeek = false) { provider ->
            val delegate = transport(provider)
            ChatTransport { request, route ->
                if (!preferences.lockScreen().pocketVoiceEnabled || !consent.accepted()) {
                    throw ProviderPipelineException(ProviderFailureKind.UNAVAILABLE)
                }
                delegate.send(request, route)
            }
        }
    }
}
