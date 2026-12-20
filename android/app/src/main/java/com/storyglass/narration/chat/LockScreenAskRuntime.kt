package com.storyglass.narration.chat

import com.storyglass.narration.providers.ChatTransportRouter

data class LockScreenAskRuntime(val generatedFake: Boolean, val transports: ChatTransportRouter)

object DisabledLockScreenAskRuntime {
    val value = LockScreenAskRuntime(false, ChatTransportRouter())
}
