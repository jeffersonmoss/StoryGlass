package com.storyglass.narration.playback.imported

import androidx.media3.session.SessionCommand

object ImportedPlaybackCommands {
    const val OPEN_BOOK = "com.storyglass.narration.OPEN_BOOK"
    const val SEEK_CANONICAL = "com.storyglass.narration.SEEK_IMPORTED_CANONICAL"
    const val STATE = "com.storyglass.narration.IMPORTED_STATE"
    const val PREVIOUS_SENTENCE = "com.storyglass.narration.PREVIOUS_SENTENCE"
    const val SELECT_SOURCE = "com.storyglass.narration.SELECT_NARRATION_SOURCE"
    const val BOOK_ID = "book_id"
    const val OFFSET = "canonical_offset"
    const val PLAY_AFTER_SEEK = "play_after_seek"
    const val GENERATION = "generation"
    const val HIGHLIGHT_START = "highlight_start"
    const val HIGHLIGHT_END = "highlight_end"
    const val CONFIRMED_OFFSET = "confirmed_canonical_offset"
    const val CONFIRMED_WORD_END = "confirmed_word_end"
    const val READY = "ready"
    const val PLAYING = "playing"
    const val EDITION_ID = "edition_id"
    const val CANONICAL_SHA256 = "canonical_sha256"
    const val SOURCE_KIND = "source_kind"
    const val ANDROID_NARRATOR_AVAILABLE = "android_narrator_available"
    const val AUDIOBOOK_AVAILABLE = "audiobook_available"
    const val AUDIOBOOK_MANIFEST = "audiobook_manifest_sha256"
    const val SEEK_SEQUENCE = "seek_sequence"

    val openBook = SessionCommand(OPEN_BOOK, android.os.Bundle.EMPTY)
    val seekCanonical = SessionCommand(SEEK_CANONICAL, android.os.Bundle.EMPTY)
    val state = SessionCommand(STATE, android.os.Bundle.EMPTY)
    val previousSentence = SessionCommand(PREVIOUS_SENTENCE, android.os.Bundle.EMPTY)
    val selectSource = SessionCommand(SELECT_SOURCE, android.os.Bundle.EMPTY)
}
