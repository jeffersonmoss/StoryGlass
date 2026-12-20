package com.storyglass.narration.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

object InstalledVoiceCatalog {
    data class Candidate(val name: String, val localeTag: String, val quality: Int, val latency: Int, val networkRequired: Boolean)

    fun rank(enginePackage: String, voices: Collection<Candidate>, preferredLocale: Locale = Locale.US): List<InstalledVoiceDescriptor> =
        voices.asSequence().filterNot { it.networkRequired }.map {
            InstalledVoiceDescriptor(InstalledVoiceIdentity(enginePackage, it.name, it.localeTag),
                "${Locale.forLanguageTag(it.localeTag).displayName} · ${it.name}", it.quality, it.latency)
        }.sortedWith(compareByDescending<InstalledVoiceDescriptor> { it.identity.localeTag == preferredLocale.toLanguageTag() }
            .thenByDescending { it.quality }.thenBy { it.latency }.thenBy { it.identity.voiceName }).toList()

    fun from(tts: TextToSpeech, preferredLocale: Locale = Locale.US): List<InstalledVoiceDescriptor> {
        val engine = tts.defaultEngine.orEmpty().ifBlank { return emptyList() }
        return rank(engine, tts.voices.orEmpty().map { it.toCandidate() }, preferredLocale)
    }

    private fun Voice.toCandidate() = Candidate(name, locale.toLanguageTag(), quality, latency, isNetworkConnectionRequired)
}
