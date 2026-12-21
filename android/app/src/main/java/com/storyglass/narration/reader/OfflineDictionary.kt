package com.storyglass.narration.reader

import android.content.res.AssetManager
import android.system.Os
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

internal data class DictionaryEntry(val word: String, val pronunciation: String, val definition: String)

/** Separates "this word is not in the dictionary" from "no dictionary could be read". */
internal sealed interface DictionaryLookup {
    data class Found(val entries: List<DictionaryEntry>) : DictionaryLookup
    data object NoEntry : DictionaryLookup
    data object Unavailable : DictionaryLookup
}

/**
 * SGD1 is local to the dictionary compiler. The original books, their offsets
 * and the StoryGlass database are independent of this optional asset.
 * A lookup reads one directory pair, one small index bucket and the matching
 * definition blocks directly from the APK. No extraction, startup or network IO.
 */
internal object OfflineDictionary {
    const val MAX_QUERY = 128
    private val whiteSpace = Regex("\\s+")
    private const val BUCKETS = 4096
    private const val MAX_BLOCK = 65536
    private const val DIRECTORY_END = 4 + (BUCKETS + 1) * 4

    /** An optional custom dictionary takes precedence over the bundled WordNet index. */
    const val PERSONAL_ASSET = "dictionary.sgd"
    const val FALLBACK_ASSET = "english.sgd"

    /**
     * Opens [PERSONAL_ASSET], or [FALLBACK_ASSET] only when the personal file is absent.
     * A missing word in a readable dictionary is [DictionaryLookup.NoEntry]; no readable
     * dictionary (absent or corrupt) is [DictionaryLookup.Unavailable].
     */
    fun lookupWithFallback(assets: AssetManager, selection: String): DictionaryLookup =
        lookupWithFallback(selection) { asset, query -> lookup(assets, query, asset) }

    /** [open] throws [java.io.FileNotFoundException] for an absent asset. */
    internal fun lookupWithFallback(
        selection: String,
        open: (asset: String, query: String) -> List<DictionaryEntry>
    ): DictionaryLookup {
        val entries = try {
            try {
                open(PERSONAL_ASSET, selection)
            } catch (_: java.io.FileNotFoundException) {
                open(FALLBACK_ASSET, selection)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return DictionaryLookup.Unavailable
        }
        return if (entries.isEmpty()) DictionaryLookup.NoEntry else DictionaryLookup.Found(entries)
    }

    fun lookup(assets: AssetManager, selection: String, asset: String = PERSONAL_ASSET): List<DictionaryEntry> =
        assets.openFd(asset).use { file ->
            lookup(selection) { offset, length ->
                require(offset >= 0 && length in 1..MAX_BLOCK && offset.toLong() + length <= file.length)
                val bytes = ByteArray(length)
                var done = 0
                while (done < length) {
                    val n = Os.pread(file.fileDescriptor, bytes, done, length - done, file.startOffset + offset + done)
                    check(n > 0)
                    done += n
                }
                bytes
            }
        }

    internal fun lookup(selection: String, read: (Int, Int) -> ByteArray): List<DictionaryEntry> {
        if (selection.length !in 1..MAX_QUERY) return emptyList()
        val original = selection.replace("\u00ad", "").trim {
            it.isWhitespace() || it in "’‘'“”\",;:!?…()[]{}"
        }
        val key = Normalizer.normalize(original, Normalizer.Form.NFC)
            .lowercase(Locale.ROOT).replace('’', '\'').replace('‘', '\'')
            .replace('‑', '-').replace('‐', '-').replace(whiteSpace, " ")
        if (key.isBlank()) return emptyList()
        require(read(0, 4).contentEquals("SGD1".toByteArray()))
        fun inflate(offset: Int, length: Int): ByteArray {
            require(offset >= DIRECTORY_END && length in 1..MAX_BLOCK)
            return InflaterInputStream(ByteArrayInputStream(read(offset, length))).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(output.size() + n <= MAX_BLOCK)
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
        }
        fun find(word: String): String? {
            val hash = CRC32().apply { update(word.toByteArray()) }.value
            val pair = ByteBuffer.wrap(read(4 + 4 * (hash % BUCKETS).toInt(), 8))
            val start = pair.int
            val bucket = String(inflate(start, pair.int - start), Charsets.UTF_8)
            val prefix = "$word\t"
            return bucket.lineSequence().firstOrNull { it.startsWith(prefix) }?.substringAfter('\t')
        }
        // Keep exact punctuation for abbreviations before trying a sentence ending.
        val bare = key.trimEnd('.')
        val matches = find(key) ?: (if (bare.isNotEmpty() && bare != key) find(bare) else null)
            ?: (if (bare.endsWith("'s")) find(bare.dropLast(2)) else null) ?: return emptyList()
        var lastOffset = -1
        var block = byteArrayOf()
        val plainSpelling = original.trimEnd('.')
        val pointers = matches.split(';')
        require(pointers.size <= 24)
        return pointers.map { pointer ->
            val (offset, length, from, size) = pointer.split(',').map(String::toInt)
            if (offset != lastOffset) {
                block = inflate(offset, length)
                lastOffset = offset
            }
            val (word, phonetic, body) = String(block, from, size, Charsets.UTF_8).split('\t', limit = 3)
            DictionaryEntry(word, phonetic, body)
        }.sortedBy { when {
            it.word == original -> 0
            it.word == plainSpelling -> 1
            it.word.equals(plainSpelling, ignoreCase = true) -> 2
            else -> 3
        } }
    }
}
