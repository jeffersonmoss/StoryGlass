package com.storyglass.narration.reader

/** Navigation history is independent of durable reading-session records. */
data class ReaderLocationTrail(val offsets: List<Int> = emptyList(), val cursor: Int = -1) {
    val canGoBack: Boolean get() = cursor > 0
    val canGoForward: Boolean get() = cursor >= 0 && cursor < offsets.lastIndex
    val currentOffset: Int? get() = offsets.getOrNull(cursor)

    fun visit(fromOffset: Int, toOffset: Int): ReaderLocationTrail {
        if (fromOffset == toOffset) return this
        val prior = if (cursor < 0) listOf(fromOffset) else offsets.take(cursor + 1)
        val origins = if (prior.lastOrNull() == fromOffset) prior else prior + fromOffset
        val next = origins + toOffset
        return ReaderLocationTrail(next, next.lastIndex)
    }

    fun back(): ReaderLocationTrail = if (canGoBack) copy(cursor = cursor - 1) else this
    fun forward(): ReaderLocationTrail = if (canGoForward) copy(cursor = cursor + 1) else this

    fun captureCurrent(offset: Int): ReaderLocationTrail = if (cursor in offsets.indices) {
        copy(offsets = offsets.mapIndexed { index, prior -> if (index == cursor) offset else prior })
    } else this
}
