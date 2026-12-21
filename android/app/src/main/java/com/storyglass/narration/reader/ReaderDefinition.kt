package com.storyglass.narration.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the offline dictionary said about one settled selection. */
internal sealed interface ReaderDefinitionState {
    /** Oversize selections, empty text, or no settled selection: no lookup runs. */
    data object NotApplicable : ReaderDefinitionState
    data object Pending : ReaderDefinitionState
    data class Found(val word: String, val entries: List<DictionaryEntry>) : ReaderDefinitionState
    data class NoEntry(val word: String) : ReaderDefinitionState
    data class Unavailable(val word: String) : ReaderDefinitionState
}

internal object ReaderDefinitionRules {
    const val PREVIEW_LINES = 3
    /** The Wikipedia footer link appears only for short selections. */
    const val WIKIPEDIA_MAX_CHARS = 64

    fun isSingleWord(word: String): Boolean = word.isNotBlank() && word.trim().none { it.isWhitespace() }

    /** Matches go in a card; a missing or unavailable single word gets a status card; unmatched phrases get the strip alone. */
    fun showsCard(state: ReaderDefinitionState): Boolean = when (state) {
        is ReaderDefinitionState.Found -> true
        is ReaderDefinitionState.NoEntry -> isSingleWord(state.word)
        is ReaderDefinitionState.Unavailable -> isSingleWord(state.word)
        ReaderDefinitionState.NotApplicable, ReaderDefinitionState.Pending -> false
    }

    fun truncated(entries: List<DictionaryEntry>): Boolean =
        entries.size > 1 || (entries.firstOrNull()?.definition?.lines()?.size ?: 0) > PREVIEW_LINES

    fun showsWikipedia(word: String): Boolean {
        val query = word.trim()
        return query.isNotEmpty() && query.length <= WIKIPEDIA_MAX_CHARS
    }

    /** A result for any other text than [word] is stale and reads as pending. */
    fun forWord(state: ReaderDefinitionState, word: String?): ReaderDefinitionState {
        if (word == null) return ReaderDefinitionState.NotApplicable
        val resultWord = when (state) {
            is ReaderDefinitionState.Found -> state.word
            is ReaderDefinitionState.NoEntry -> state.word
            is ReaderDefinitionState.Unavailable -> state.word
            ReaderDefinitionState.NotApplicable, ReaderDefinitionState.Pending -> return ReaderDefinitionState.Pending
        }
        return if (resultWord == word) state else ReaderDefinitionState.Pending
    }

    fun statusText(state: ReaderDefinitionState): String? = when (state) {
        is ReaderDefinitionState.NoEntry -> "No entry for “${state.word.trim()}”"
        is ReaderDefinitionState.Unavailable -> "Offline dictionary unavailable"
        else -> null
    }
}

/**
 * Runs one offline lookup per settled selection. A late result for an earlier selection is dropped:
 * the producer is keyed by the selected text and cancelled when it changes or the selection clears.
 */
@Composable
internal fun rememberReaderDefinitionState(text: String, selection: ReaderTextSelection?): ReaderDefinitionState {
    val word = remember(text, selection) {
        selection?.takeIf { it.endUtf16 <= text.length && it.endUtf16 - it.startUtf16 in 1..OfflineDictionary.MAX_QUERY }
            ?.let { text.substring(it.startUtf16, it.endUtf16) }
            ?.takeIf { it.isNotBlank() }
    }
    val assets = LocalContext.current.assets
    val produced by produceState<ReaderDefinitionState>(
        if (word == null) ReaderDefinitionState.NotApplicable else ReaderDefinitionState.Pending, assets, word
    ) {
        if (word == null) {
            value = ReaderDefinitionState.NotApplicable
            return@produceState
        }
        value = ReaderDefinitionState.Pending
        val result = withContext(Dispatchers.IO) { OfflineDictionary.lookupWithFallback(assets, word) }
        value = when (result) {
            is DictionaryLookup.Found -> ReaderDefinitionState.Found(word, result.entries)
            DictionaryLookup.NoEntry -> ReaderDefinitionState.NoEntry(word)
            DictionaryLookup.Unavailable -> ReaderDefinitionState.Unavailable(word)
        }
    }
    // The producer restarts one frame after the key changes; never show that frame's stale result.
    return ReaderDefinitionRules.forWord(produced, word)
}

/**
 * The definition card body. Collapsed, it shows the first sense lines in a scrollable column so the
 * placement can measure its natural height; More expands to every entry in a lazy list capped by
 * the placement. Online links run only on an explicit tap.
 */
@Composable
internal fun ReaderDefinitionCard(
    state: ReaderDefinitionState,
    expanded: Boolean,
    onMore: () -> Unit,
    showWikipedia: Boolean,
    onWikipedia: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.testTag("reader-definition")) {
        val bodyModifier = Modifier.weight(1f, fill = false).fillMaxWidth()
        val padding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
        val status = ReaderDefinitionRules.statusText(state)
        val entries = (state as? ReaderDefinitionState.Found)?.entries.orEmpty()
        if (status != null) {
            Column(bodyModifier.verticalScroll(rememberScrollState()).padding(padding)) {
                Text(
                    status, fontSize = 16.sp, lineHeight = 21.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        } else if (expanded) {
            // Common words can have dozens of senses. Only lay out visible lines.
            LazyColumn(bodyModifier.testTag("reader-definition-full"), contentPadding = padding) {
                entries.forEachIndexed { index, entry ->
                    item {
                        if (index > 0) HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        DefinitionHeadword(entry, announce = false)
                    }
                    items(entry.definition.lines()) { line -> DefinitionLine(line) }
                }
            }
        } else {
            Column(bodyModifier.verticalScroll(rememberScrollState()).padding(padding)) {
                entries.firstOrNull()?.let { entry ->
                    DefinitionHeadword(entry, announce = true)
                    entry.definition.lines().take(ReaderDefinitionRules.PREVIEW_LINES).forEach { DefinitionLine(it) }
                }
            }
        }
        val more = !expanded && status == null && ReaderDefinitionRules.truncated(entries)
        if (more || showWikipedia) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                if (more) TextButton(
                    onMore,
                    Modifier.testTag("reader-definition-more")
                        .semantics { contentDescription = "More: show the full offline definition" }
                ) { Text("More") }
                Spacer(Modifier.weight(1f))
                if (showWikipedia) TextButton(
                    onWikipedia,
                    Modifier.testTag("reader-selection-wikipedia")
                        .semantics { contentDescription = "Search Wikipedia for the selected words" }
                ) { Text("Wikipedia") }
            }
        }
    }
}

@Composable
private fun DefinitionHeadword(entry: DictionaryEntry, announce: Boolean) {
    Text(
        entry.word, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 26.sp,
        modifier = Modifier.semantics {
            heading()
            if (announce) liveRegion = LiveRegionMode.Polite
        }
    )
    if (entry.pronunciation.isNotEmpty()) Text(
        entry.pronunciation, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 16.sp, lineHeight = 21.sp
    )
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun DefinitionLine(line: String) {
    Text(line, fontSize = 16.sp, lineHeight = 21.sp)
}
