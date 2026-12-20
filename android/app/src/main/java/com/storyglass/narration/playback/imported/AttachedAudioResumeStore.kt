package com.storyglass.narration.playback.imported

import android.content.Context
import com.storyglass.narration.audiobook.AudiobookCueContract

/** Private, per-edition receipt for resuming verified attached audio without storing book text. */
class AttachedAudioResumeStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    data class Receipt(
        val editionId: String,
        val audioSha256: String,
        val trackId: String,
        val confirmedCanonicalOffset: Int,
        val positionMs: Long
    ) {
        init {
            require(AudiobookCueContract.SHA256.matches(editionId))
            require(AudiobookCueContract.SHA256.matches(audioSha256))
            require(AudiobookCueContract.TRACK_ID.matches(trackId))
            require(confirmedCanonicalOffset >= 0)
            require(positionMs >= 0)
        }

        internal fun matches(
            editionId: String,
            audioSha256: String,
            trackId: String,
            durationMs: Long
        ): Boolean = this.editionId == editionId && this.audioSha256 == audioSha256 &&
            this.trackId == trackId && positionMs in 0..durationMs
    }

    fun save(receipt: Receipt) {
        preferences.edit()
            .putString(key(receipt.editionId, AUDIO_SHA), receipt.audioSha256)
            .putString(key(receipt.editionId, TRACK_ID), receipt.trackId)
            .putInt(key(receipt.editionId, CONFIRMED_OFFSET), receipt.confirmedCanonicalOffset)
            .putLong(key(receipt.editionId, POSITION_MS), receipt.positionMs)
            .apply()
    }

    /** Returns a receipt only when the saved confirmed boundary is the requested activation boundary. */
    fun load(editionId: String, requestedConfirmedOffset: Int): Receipt? {
        return runCatching {
            require(AudiobookCueContract.SHA256.matches(editionId))
            require(requestedConfirmedOffset >= 0)
            val audioSha256 = preferences.getString(key(editionId, AUDIO_SHA), null)
            val trackId = preferences.getString(key(editionId, TRACK_ID), null)
            if (audioSha256 == null || trackId == null) null else Receipt(
                editionId, audioSha256, trackId,
                preferences.getInt(key(editionId, CONFIRMED_OFFSET), -1),
                preferences.getLong(key(editionId, POSITION_MS), -1L)
            ).takeIf { it.confirmedCanonicalOffset == requestedConfirmedOffset }
        }.getOrNull()
    }

    fun clear(editionId: String) {
        if (!AudiobookCueContract.SHA256.matches(editionId)) return
        preferences.edit()
            .remove(key(editionId, AUDIO_SHA))
            .remove(key(editionId, TRACK_ID))
            .remove(key(editionId, CONFIRMED_OFFSET))
            .remove(key(editionId, POSITION_MS))
            .apply()
    }

    private fun key(editionId: String, field: String): String = "edition:$editionId:$field"

    private companion object {
        const val PREFERENCES = "attached_audio_resume_v1"
        const val AUDIO_SHA = "audio_sha256"
        const val TRACK_ID = "track_id"
        const val CONFIRMED_OFFSET = "confirmed_offset"
        const val POSITION_MS = "position_ms"
    }
}

internal fun shouldCheckpointAttachedAudio(
    lastCheckpointAtMs: Long?, nowMs: Long, force: Boolean,
    intervalMs: Long
): Boolean = force || lastCheckpointAtMs == null ||
    (nowMs >= lastCheckpointAtMs && nowMs - lastCheckpointAtMs >= intervalMs)
