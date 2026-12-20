package com.storyglass.narration.reader

import android.content.Context
import com.storyglass.narration.importer.PageIndex
import java.util.Locale

enum class ReaderProgressMode { PERCENTAGE, LOCATION, PAGE, HIDDEN }

enum class ReaderNarrationSource { ANDROID_VOICE, AUDIOBOOK }

object ReaderProgressPresentation {
    fun percent(offset: Int, canonicalLength: Int): Int {
        if (canonicalLength <= 0) return 0
        return ((offset.coerceIn(0, canonicalLength).toLong() * 100L) / canonicalLength).toInt()
    }

    fun next(current: ReaderProgressMode, pageAvailable: Boolean): ReaderProgressMode = when (current) {
        ReaderProgressMode.LOCATION -> ReaderProgressMode.PERCENTAGE
        ReaderProgressMode.PERCENTAGE -> if (pageAvailable) ReaderProgressMode.PAGE else ReaderProgressMode.HIDDEN
        ReaderProgressMode.PAGE -> ReaderProgressMode.HIDDEN
        ReaderProgressMode.HIDDEN -> ReaderProgressMode.LOCATION
    }

    fun label(mode: ReaderProgressMode, offset: Int, canonicalLength: Int, pageLabel: String?): String = when (mode) {
        ReaderProgressMode.PERCENTAGE -> "${percent(offset, canonicalLength)}%"
        ReaderProgressMode.LOCATION -> "Location ${String.format(Locale.US, "%,d", offset.coerceAtLeast(0))}"
        ReaderProgressMode.PAGE -> pageLabel?.let { "Page $it" }.orEmpty()
        ReaderProgressMode.HIDDEN -> ""
    }

    fun contentDescription(mode: ReaderProgressMode, label: String): String = if (mode == ReaderProgressMode.HIDDEN) {
        "Reading progress hidden. Tap to show location"
    } else {
        "Reading progress $label. Tap for next display"
    }
}

data class ReaderPositionSummary(
    val location: String,
    val page: String?,
    val percentage: String
)

object ReaderPositionPresentation {
    fun summary(currentOffset: Int, canonicalLength: Int, pageIndex: PageIndex?): ReaderPositionSummary {
        val total = canonicalLength.coerceAtLeast(0)
        val current = currentOffset.coerceIn(0, total)
        val page = pageIndex?.at(current)?.let { currentPage ->
            val count = pageIndex.pages.size
            "Page ${currentPage.label} of $count ${if (count == 1) "page" else "pages"}"
        }
        return ReaderPositionSummary(
            location = "Location ${String.format(Locale.US, "%,d", current)} of ${String.format(Locale.US, "%,d", total)}",
            page = page,
            percentage = "${ReaderProgressPresentation.percent(current, total)}% through"
        )
    }
}

class ReaderProgressModeStore(context: Context) {
    private val preferences = context.getSharedPreferences("reader_presentation", Context.MODE_PRIVATE)

    fun paged(): Boolean = preferences.getBoolean("paged", false)
    fun setPaged(enabled: Boolean) { preferences.edit().putBoolean("paged", enabled).apply() }

    fun load(): ReaderProgressMode = runCatching {
        ReaderProgressMode.valueOf(preferences.getString(KEY, ReaderProgressMode.PERCENTAGE.name).orEmpty())
    }.getOrDefault(ReaderProgressMode.PERCENTAGE)

    fun save(mode: ReaderProgressMode): ReaderProgressMode = mode.also {
        preferences.edit().putString(KEY, it.name).apply()
    }

    private companion object { const val KEY = "progress_display_mode" }
}

object ReaderDirectNavigation {
    fun location(input: String, canonicalLength: Int): Int? = input.trim().replace(",", "").toIntOrNull()
        ?.takeIf { it in 0..canonicalLength.coerceAtLeast(0) }

    fun page(input: String, pageIndex: PageIndex?): Int? = pageIndex?.offsetFor(input)
}

data class ReaderSearchMatch(val canonicalOffset: Int, val endExclusive: Int, val snippet: String)
data class ReaderSearchResults(val matches: List<ReaderSearchMatch>, val truncated: Boolean)

object ReaderBookSearch {
    const val MAX_RESULTS = 200
    private const val SNIPPET_CONTEXT = 64

    fun find(canonicalText: String, rawQuery: String): ReaderSearchResults {
        val query = rawQuery.trim()
        if (query.isEmpty() || canonicalText.isEmpty()) return ReaderSearchResults(emptyList(), false)
        val matches = mutableListOf<ReaderSearchMatch>()
        var from = 0
        while (from <= canonicalText.length - query.length) {
            val index = canonicalText.indexOf(query, from, ignoreCase = true)
            if (index < 0) break
            if (matches.size == MAX_RESULTS) return ReaderSearchResults(matches, true)
            val end = index + query.length
            val snippetStart = (index - SNIPPET_CONTEXT).coerceAtLeast(0)
            val snippetEnd = (end + SNIPPET_CONTEXT).coerceAtMost(canonicalText.length)
            val body = canonicalText.substring(snippetStart, snippetEnd).replace(Regex("\\s+"), " ").trim()
            matches += ReaderSearchMatch(
                canonicalOffset = index,
                endExclusive = end,
                snippet = (if (snippetStart > 0) "…" else "") + body +
                    (if (snippetEnd < canonicalText.length) "…" else "")
            )
            from = (index + query.length.coerceAtLeast(1)).coerceAtMost(canonicalText.length)
        }
        return ReaderSearchResults(matches, false)
    }
}
