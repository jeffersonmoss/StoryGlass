package com.storyglass.narration.playback.imported

import android.content.Context

/** Per-edition playback-source preference. A missing preference keeps audiobook-first behavior. */
class NarrationSourcePreferenceStore(context: Context) {
    private val preferences = context.getSharedPreferences("narration_source_v1", Context.MODE_PRIVATE)

    fun load(editionId: String): String? = preferences.getString(key(editionId), null)
        ?.takeIf(NarrationSourceSelection::isSupported)

    fun save(editionId: String, sourceKind: String) {
        require(NarrationSourceSelection.isSupported(sourceKind))
        preferences.edit().putString(key(editionId), sourceKind).apply()
    }

    private fun key(editionId: String): String {
        require(editionId.isNotBlank() && editionId.length <= 128)
        return "edition:$editionId"
    }
}

object NarrationSourceSelection {
    fun isSupported(sourceKind: String): Boolean = sourceKind == CanonicalNarrationEngine.SOURCE_GENERATED_TTS ||
        sourceKind == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK

    fun resolve(preferred: String?, audiobookAvailable: Boolean): String = when {
        preferred == CanonicalNarrationEngine.SOURCE_GENERATED_TTS -> CanonicalNarrationEngine.SOURCE_GENERATED_TTS
        audiobookAvailable -> CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK
        else -> CanonicalNarrationEngine.SOURCE_GENERATED_TTS
    }
}
