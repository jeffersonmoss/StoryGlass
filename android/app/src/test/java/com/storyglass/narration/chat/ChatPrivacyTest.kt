package com.storyglass.narration.chat

import org.junit.Assert.*
import org.junit.Test

class ChatPrivacyTest {
    @Test fun previewRemainsBoundedAndProductionSurfaceIsAbsent() {
        val answer = NormalizedAnswer("word ".repeat(100))
        assertTrue(AnswerPreview.from(answer).codePointCount(0, AnswerPreview.from(answer).length) <= 240)
        assertFalse(LockScreenAskActivation.SURFACE_ENABLED)
        assertTrue(ChatNotifications.LIVE_NETWORKING_DISABLED)
        val source = java.io.File("src/main/java/com/storyglass/narration/chat/ChatNotifications.kt").readText()
        assertTrue(source.contains("setAuthenticationRequired(false)"))
        assertTrue(source.contains("setAllowGeneratedReplies(false)"))
        assertTrue(source.contains("setAllowSystemGeneratedContextualActions(false)"))
        assertTrue(source.contains("Notification.VISIBILITY_PRIVATE"))
        assertTrue(source.contains("setPublicVersion(publicVersion)"))
    }
}
