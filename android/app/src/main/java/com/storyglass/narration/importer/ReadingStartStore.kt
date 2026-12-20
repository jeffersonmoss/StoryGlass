package com.storyglass.narration.importer

import android.content.Context
import com.storyglass.narration.persistence.ImportedEditionEntity

/** Edition-bound metadata, not a reader cursor. Refreshes never navigate the reader. */
class ReadingStartStore(context: Context) {
    private val preferences = context.getSharedPreferences("reading-start-v1", Context.MODE_PRIVATE)

    fun record(identity: EditionIdentity, offset: Int?, explicitResume: Boolean) {
        require(offset == null || offset in 0 until identity.canonicalLength)
        if (offset == null && !explicitResume) return
        val key = identity.editionId
        val edit = preferences.edit().putString("$key.canonical", identity.canonicalSha256)
            .putInt("$key.length", identity.canonicalLength)
        if (offset != null) edit.putInt("$key.start", offset)
        // Once an explicit cursor was supplied (including zero), subsequent metadata cannot erase it.
        if (explicitResume) edit.putBoolean("$key.resume", true)
        check(edit.commit()) { "Could not persist reading-start metadata" }
    }

    fun firstOpenOffset(edition: ImportedEditionEntity): Int? {
        val key = edition.editionId
        if (preferences.getString("$key.canonical", null) != edition.canonicalSha256 ||
            preferences.getInt("$key.length", -1) != edition.canonicalLength ||
            preferences.getBoolean("$key.resume", false) || !preferences.contains("$key.start")) return null
        return preferences.getInt("$key.start", -1).takeIf { it in 0 until edition.canonicalLength }
    }
}
