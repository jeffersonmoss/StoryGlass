package com.storyglass.narration.importer

import kotlinx.coroutines.sync.Mutex

/** Serializes publication/rollback across book, Bible, audiobook and complete-book import paths. */
internal object LibraryImportLock {
    val mutex = Mutex()
}
