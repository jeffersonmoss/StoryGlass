package com.storyglass.narration.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lives only for the selected span. A late result cannot replace a newer selection. */
@Composable
internal fun ReaderDefinition(text: String, selection: ReaderTextSelection, height: Dp) {
    val count = selection.endUtf16 - selection.startUtf16
    if (count !in 1..OfflineDictionary.MAX_QUERY || height < 48.dp) return
    val word = remember(text, selection) { text.substring(selection.startUtf16, selection.endUtf16) }
    val assets = LocalContext.current.assets
    var result by remember(word) { mutableStateOf<List<DictionaryEntry>?>(null) }
    var unavailable by remember(word) { mutableStateOf(false) }
    LaunchedEffect(assets, word) {
        try {
            result = withContext(Dispatchers.IO) { OfflineDictionary.lookup(assets, word) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: java.io.FileNotFoundException) {
            // Ordinary builds may deliberately omit the personal dictionary.
            return@LaunchedEffect
        } catch (_: Exception) {
            unavailable = true
        }
    }
    val matches = result
    if (matches == null && !unavailable) return
    if (matches.isNullOrEmpty() && word.any { it.isWhitespace() }) return
    key(word) {
        // Common words can have dozens of senses. Only lay out visible lines.
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = height).testTag("reader-definition"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
        ) {
            if (matches.isNullOrEmpty()) {
                item {
                    Text(when {
                        unavailable -> "Offline dictionary unavailable"
                        else -> "No entry for “$word”"
                    }, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                matches.forEachIndexed { index, entry ->
                    item {
                        if (index > 0) HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        Text(entry.word, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 26.sp)
                        if (entry.pronunciation.isNotEmpty()) Text(
                            entry.pronunciation, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    items(entry.definition.lines()) { line ->
                        Text(line, fontSize = 16.sp, lineHeight = 21.sp)
                    }
                }
            }
        }
        HorizontalDivider()
    }
}
