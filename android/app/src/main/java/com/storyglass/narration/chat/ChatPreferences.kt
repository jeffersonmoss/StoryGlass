package com.storyglass.narration.chat

import android.content.Context
import com.storyglass.narration.models.BuiltInModels

data class LockScreenPreferences(
    val textEnabled: Boolean = false,
    val answerPreviewEnabled: Boolean = false,
    val fakeVoiceEnabled: Boolean = false,
    val pocketVoiceEnabled: Boolean = false,
    val answerSpeechEnabled: Boolean = false
)

class ChatPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("chat_privacy", Context.MODE_PRIVATE)

    fun lockScreen(): LockScreenPreferences = LockScreenPreferences(
        textEnabled = prefs.getBoolean(TEXT, false),
        answerPreviewEnabled = prefs.getBoolean(PREVIEW, false),
        fakeVoiceEnabled = prefs.getBoolean(VOICE, false),
        pocketVoiceEnabled = prefs.getBoolean(POCKET_VOICE, false),
        answerSpeechEnabled = prefs.getBoolean(ANSWER_SPEECH, false)
    )
    fun selectedModelId(): String = prefs.getString(MODEL, BuiltInModels.OPENROUTER.id) ?: BuiltInModels.OPENROUTER.id
    fun spoilerMode(): SpoilerMode = runCatching { SpoilerMode.valueOf(prefs.getString(MODE, SpoilerMode.OFF.name)!!) }.getOrDefault(SpoilerMode.OFF)
    fun setText(value: Boolean) { prefs.edit().putBoolean(TEXT, value).apply() }
    fun setPreview(value: Boolean) { prefs.edit().putBoolean(PREVIEW, value).apply() }
    fun setFakeVoice(value: Boolean) { prefs.edit().putBoolean(VOICE, value).apply() }
    fun setPocketVoiceEnabled(value: Boolean) { prefs.edit().putBoolean(POCKET_VOICE, value).apply() }
    fun setPocketAnswerSpeechEnabled(value: Boolean) { prefs.edit().putBoolean(ANSWER_SPEECH, value).apply() }
    fun setModel(id: String) { prefs.edit().putString(MODEL, id).apply() }
    fun setMode(mode: SpoilerMode) { prefs.edit().putString(MODE, mode.name).apply() }
    fun runtimeDiagnosticsEnabled(): Boolean = prefs.getBoolean(DIAGNOSTICS, false)
    fun setRuntimeDiagnostics(value: Boolean) { prefs.edit().putBoolean(DIAGNOSTICS, value).apply() }

    companion object {
        private const val TEXT = "lock_screen_text_enabled"
        private const val PREVIEW = "lock_screen_answer_preview_enabled"
        private const val VOICE = "lock_screen_fake_voice_enabled"
        private const val POCKET_VOICE = "pocket_voice_enabled"
        private const val ANSWER_SPEECH = "pocket_answer_speech_enabled"
        private const val MODEL = "selected_model_stable_id"
        private const val MODE = "selected_spoiler_mode"
        private const val DIAGNOSTICS = "runtime_diagnostics_enabled"
    }
}

enum class FakeVoiceState { IDLE, LISTENING_WITHOUT_MICROPHONE, READY_TO_SUBMIT }

class FakeVoiceCoordinator {
    var state: FakeVoiceState = FakeVoiceState.IDLE
        private set
    fun onContentFreeAsk(enabled: Boolean): FakeVoiceState {
        state = if (!enabled) FakeVoiceState.IDLE else when (state) {
            FakeVoiceState.IDLE -> FakeVoiceState.LISTENING_WITHOUT_MICROPHONE
            FakeVoiceState.LISTENING_WITHOUT_MICROPHONE -> FakeVoiceState.READY_TO_SUBMIT
            FakeVoiceState.READY_TO_SUBMIT -> FakeVoiceState.IDLE
        }
        return state
    }
}
