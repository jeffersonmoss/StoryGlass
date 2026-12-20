package com.storyglass.narration.voice

import java.util.Locale

data class InstalledVoiceFamily(
    val key: String,
    val label: String,
    val representative: InstalledVoiceIdentity,
    val members: List<InstalledVoiceIdentity>
)

object InstalledVoiceFamilies {
    fun from(
        voices: List<InstalledVoiceIdentity>,
        selected: InstalledVoiceIdentity?
    ): List<InstalledVoiceFamily> = voices.distinct().groupBy(::familyKey).map { (key, members) ->
        val ordered = members.sortedWith(
            compareByDescending<InstalledVoiceIdentity> { it == selected }
                .thenByDescending { it.localeTag.equals(Locale.US.toLanguageTag(), ignoreCase = true) }
                .thenByDescending { it.localeTag.startsWith("en-", ignoreCase = true) }
                .thenBy { it.localeTag }
                .thenBy { it.voiceName }
        )
        InstalledVoiceFamily(
            key = key,
            label = "${familyStem(ordered.first().voiceName).uppercase(Locale.US)} family",
            representative = ordered.first(),
            members = ordered
        )
    }.sortedWith(
        compareByDescending<InstalledVoiceFamily> { selected in it.members }
            .thenBy { it.label }
            .thenBy { it.key }
    )

    fun displayName(identity: InstalledVoiceIdentity): String {
        val locale = Locale.forLanguageTag(identity.localeTag)
        return "${locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }} · ${identity.voiceName}"
    }

    internal fun familyStem(voiceName: String): String {
        val normalized = voiceName.lowercase(Locale.US)
        val privateCode = Regex("(?:^|-)x-([a-z0-9]+)").find(normalized)?.groupValues?.get(1)
        if (!privateCode.isNullOrBlank()) return privateCode.dropVariant()
        return normalized
            .replace(Regex("(?:[#_-](?:male|female)?\\d+)+"), "")
            .removeSuffix("-local")
            .removeSuffix("-network")
            .trim('-', '_', '#')
            .ifBlank { "other" }
    }

    private fun familyKey(identity: InstalledVoiceIdentity): String =
        "${identity.enginePackage}\n${familyStem(identity.voiceName)}"

    private fun String.dropVariant(): String = when {
        length >= 3 && last().isLetter() -> dropLast(1)
        else -> this
    }.ifBlank { this }
}
