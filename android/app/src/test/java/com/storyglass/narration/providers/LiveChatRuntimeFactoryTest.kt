package com.storyglass.narration.providers

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.chat.NormalizedPrompt
import com.storyglass.narration.chat.SpoilerGate
import com.storyglass.narration.chat.SpoilerMode
import com.storyglass.narration.chat.ChatPreferences
import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.models.ModelCompatibility
import com.storyglass.narration.settings.LockScreenAskConsentStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LiveChatRuntimeFactoryTest {
    @Test fun inAppRoutesWorkWithoutConsentAndIgnoreAnOldDecline() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val legacyConsent = context.noBackupFilesDir.resolve("live-chat-consent-v4.txt")
        assertFalse(legacyConsent.exists())
        fun checkRoutes() {
            val router = LiveChatRuntimeFactory.inApp(context)
            Provider.entries.forEach { assertTrue(router.forProvider(it) is LiveChatHttpTransport) }
        }
        checkRoutes()
        legacyConsent.writeText("live-chat-consent-v4:declined")
        checkRoutes()
    }

    @Test fun factoryRoutesInAppProviders() = runBlocking {
        assertTrue(LiveChatActivation.ENABLED)
        assertTrue(LiveChatActivation.DIRECT_GEMINI_ANDROID_ENABLED)
        val request = ProviderReadyRequest.afterSpoilerGate(
            SpoilerGate(emptyList()).build(NormalizedPrompt("generated question"), emptyList(), SpoilerMode.OFF, 0))
        val routed = mutableListOf<Provider>()
        val router = LiveChatRuntimeFactory.router { expected -> ChatTransport { _, route ->
            assertEquals(expected, route.provider)
            routed += route.provider
            ProviderWireResponse(200, "{}")
        } }
        router.forProvider(Provider.OPENROUTER).send(request, ModelCompatibility.validate(BuiltInModels.OPENROUTER))
        router.forProvider(Provider.GEMINI).send(request, ModelCompatibility.validate(BuiltInModels.GEMINI))
        router.forProvider(Provider.DEEPSEEK).send(request, ModelCompatibility.validate(BuiltInModels.DEEPSEEK))
        assertEquals(listOf(Provider.OPENROUTER, Provider.GEMINI, Provider.DEEPSEEK), routed)
    }

    @Test fun directDeepSeekUsesItsOwnEndpointAndDecodesUsageWithoutProviderCost() {
        val request = ProviderReadyRequest.afterSpoilerGate(
            SpoilerGate(emptyList()).build(NormalizedPrompt("generated question"), emptyList(), SpoilerMode.OFF, 0))
        val post = LiveChatWireContract.deepSeek(request, ModelCompatibility.validate(BuiltInModels.DEEPSEEK))
        assertEquals("https://api.deepseek.com/chat/completions", post.endpoint)
        assertEquals("Authorization", post.credentialHeader)
        val body = org.json.JSONObject(post.body.toString(Charsets.UTF_8))
        assertEquals("deepseek-flash", body.getString("model"))
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertFalse(body.has("provider"))
        val completion = DeepSeekChatCodec.decode(
            """{"choices":[{"finish_reason":"stop","message":{"content":"A generated answer."}}],"usage":{"prompt_tokens":12,"completion_tokens":4}}""")
        assertEquals(Provider.DEEPSEEK, completion.usage.provider)
        assertEquals(4, completion.usage.outputTokens)
        assertEquals(CostProvenance.UNAVAILABLE, completion.usage.costProvenance)
    }

    @Test fun pocketRouteUsesItsOwnRevocableConsent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = ChatPreferences(context)
        val pocketConsent = LockScreenAskConsentStore(context)
        preferences.setPocketVoiceEnabled(true)
        assertTrue(pocketConsent.write(true))
        val request = ProviderReadyRequest.afterSpoilerGate(
            SpoilerGate(emptyList()).build(NormalizedPrompt("pocket question"), emptyList(), SpoilerMode.OFF, 0))
        val pocketCalls = mutableListOf<Provider>()
        val pocket = PocketAskRuntimeFactory.router(context) { expected -> ChatTransport { _, route ->
            pocketCalls += route.provider
            assertEquals(expected, route.provider)
            ProviderWireResponse(200, "{}")
        } }

        pocket.forProvider(Provider.OPENROUTER).send(request, ModelCompatibility.validate(BuiltInModels.OPENROUTER))
        val pocketDeepSeek = runCatching {
            pocket.forProvider(Provider.DEEPSEEK).send(request, ModelCompatibility.validate(BuiltInModels.DEEPSEEK))
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.UNAVAILABLE, pocketDeepSeek.kind)
        preferences.setPocketVoiceEnabled(false)
        val voiceRevokedFailure = runCatching {
            pocket.forProvider(Provider.GEMINI).send(request, ModelCompatibility.validate(BuiltInModels.GEMINI))
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.UNAVAILABLE, voiceRevokedFailure.kind)
        preferences.setPocketVoiceEnabled(true)
        assertTrue(pocketConsent.write(false))
        val consentRevokedFailure = runCatching {
            pocket.forProvider(Provider.GEMINI).send(request, ModelCompatibility.validate(BuiltInModels.GEMINI))
        }.exceptionOrNull() as ProviderPipelineException
        assertEquals(ProviderFailureKind.UNAVAILABLE, consentRevokedFailure.kind)
        assertEquals(listOf(Provider.OPENROUTER), pocketCalls)
        preferences.setPocketVoiceEnabled(false)
    }
}
