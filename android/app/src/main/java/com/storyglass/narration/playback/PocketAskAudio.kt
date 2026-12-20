package com.storyglass.narration.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.storyglass.narration.playback.imported.ImportedChunker
import com.storyglass.narration.voice.InstalledVoiceIdentity
import java.util.concurrent.atomic.AtomicLong

class PocketAskCues {
    private val tones = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 55) }.getOrNull()
    fun started() { tones?.startTone(ToneGenerator.TONE_PROP_ACK, 120) }
    fun stopped() { tones?.startTone(ToneGenerator.TONE_PROP_BEEP, 100) }
    fun failed() { tones?.startTone(ToneGenerator.TONE_PROP_NACK, 180) }
    fun release() { tones?.release() }
}

/** Separate installed-TTS instance so answer speech cannot replace narration synthesis callbacks. */
class PocketAnswerSpeaker(context: Context) {
    private val ids = AtomicLong()
    private var ready = false
    private var closed = false
    private val utterances = PocketUtteranceCompletion()
    private val tts = TextToSpeech(context.applicationContext) { status ->
        synchronized(this) {
            if (!closed) ready = status == TextToSpeech.SUCCESS
        }
    }

    init {
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                takeCompletion(utteranceId, terminalOnly = true)?.invoke()
            }
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) {
                takeCompletion(utteranceId, terminalOnly = false)?.invoke()
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                takeCompletion(utteranceId, terminalOnly = false)?.invoke()
            }
        })
    }

    @Synchronized fun speak(
        text: String,
        preferred: InstalledVoiceIdentity?,
        onComplete: () -> Unit
    ): Boolean {
        val wanted = preferred ?: return false
        if (closed || !ready || text.isBlank() || tts.defaultEngine != wanted.enginePackage) return false
        val voice = tts.voices.orEmpty().firstOrNull {
            it.name == wanted.voiceName && it.locale.toLanguageTag().equals(wanted.localeTag, true) &&
                !it.isNetworkConnectionRequired
        } ?: return false
        if (tts.setVoice(voice) != TextToSpeech.SUCCESS) return false
        clearLocked()
        val chunks = ImportedChunker.chunk(text, TextToSpeech.getMaxSpeechInputLength())
        val generation = ids.incrementAndGet()
        val utteranceIds = chunks.indices.map { "pocket-answer-$generation-$it" }
        utterances.arm(utteranceIds.toSet(), utteranceIds.last(), onComplete)
        chunks.forEachIndexed { index, chunk ->
            val id = utteranceIds[index]
            val queue = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (tts.speak(chunk.text, queue, Bundle(), id) != TextToSpeech.SUCCESS) {
                clearLocked()
                runCatching { tts.stop() }
                return false
            }
        }
        return true
    }

    fun cancel() {
        synchronized(this) { clearLocked() }
        runCatching { tts.stop() }
    }

    fun release() {
        synchronized(this) {
            closed = true
            ready = false
            clearLocked()
        }
        runCatching { tts.stop() }
        tts.shutdown()
    }

    private fun takeCompletion(utteranceId: String?, terminalOnly: Boolean): (() -> Unit)? =
        synchronized(this) {
            utterances.take(utteranceId, terminalOnly)
        }

    private fun clearLocked() {
        utterances.clear()
    }
}

internal class PocketUtteranceCompletion {
    private var completion: (() -> Unit)? = null
    private var terminalId: String? = null
    private var activeIds = emptySet<String>()

    @Synchronized fun arm(ids: Set<String>, terminalId: String, callback: () -> Unit) {
        require(ids.isNotEmpty() && terminalId in ids)
        activeIds = ids
        this.terminalId = terminalId
        completion = callback
    }

    @Synchronized fun take(id: String?, terminalOnly: Boolean): (() -> Unit)? {
        if (id == null || id !in activeIds || terminalOnly && id != terminalId) return null
        return completion.also { clear() }
    }

    @Synchronized fun clear() {
        completion = null
        terminalId = null
        activeIds = emptySet()
    }
}
