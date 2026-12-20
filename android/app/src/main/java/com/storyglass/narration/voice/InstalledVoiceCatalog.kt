package com.storyglass.narration.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

object InstalledVoiceCatalog {
    data class Candidate(
        val name: String, val localeTag: String, val quality: Int, val latency: Int,
        val networkRequired: Boolean, val installed: Boolean = true
    )

    fun rank(enginePackage: String, voices: Collection<Candidate>, preferredLocale: Locale = Locale.US): List<InstalledVoiceDescriptor> =
        voices.asSequence().filter { it.installed && !it.networkRequired }.map {
            InstalledVoiceDescriptor(InstalledVoiceIdentity(enginePackage, it.name, it.localeTag),
                "${Locale.forLanguageTag(it.localeTag).displayName} · ${it.name}", it.quality, it.latency)
        }.sortedWith(compareByDescending<InstalledVoiceDescriptor> { it.identity.localeTag == preferredLocale.toLanguageTag() }
            .thenByDescending { it.quality }.thenBy { it.latency }.thenBy { it.identity.voiceName }).toList()

    fun from(tts: TextToSpeech, preferredLocale: Locale = Locale.US): List<InstalledVoiceDescriptor> {
        val engine = tts.defaultEngine.orEmpty().ifBlank { return emptyList() }
        return rank(engine, tts.voices.orEmpty().map { it.toCandidate() }, preferredLocale)
    }

    /** A system default may be online or absent. Try only available local voices.
     * A temporary fallback must never overwrite the reader's selected voice. */
    internal fun selectForStartup(
        ranked: List<InstalledVoiceDescriptor>,
        preferred: InstalledVoiceIdentity?,
        systemVoiceName: String?,
        accept: (InstalledVoiceIdentity) -> Boolean
    ): InstalledVoiceIdentity? = ranked.sortedBy {
        when {
            it.identity == preferred -> 0
            it.identity.voiceName == systemVoiceName -> 1
            else -> 2
        }
    }.firstOrNull { accept(it.identity) }?.identity

    private fun Voice.toCandidate() = Candidate(
        name, locale.toLanguageTag(), quality, latency, isNetworkConnectionRequired,
        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty()
    )
}
