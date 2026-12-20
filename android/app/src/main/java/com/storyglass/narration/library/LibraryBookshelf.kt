package com.storyglass.narration.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyglass.narration.R
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription

/*
 * Ledger shelf.
 *
 * The screen is assembled by MainActivity, which owns the lazy shelf, the safe-inset root, and
 * the authenticated-edition state. This file owns the visual system only: no cards, no borders
 * and no rounded containers. Each book is one ledger entry, a serif title followed by a
 * progress rule that stretches across whatever gap is left before the percentage, so the bar
 * doubles as the leader that carries the eye to the number.
 *
 * Deliberate constraints:
 *  - The whole book entry is one target: tap selects, double tap opens. The options menu is
 *    independent and never selects or opens.
 *  - The progress node stays a sibling of the title, never a descendant, so its automation tag
 *    survives the card's merged semantics.
 *  - The Import book control contains no other text node, so its marker stays exact.
 *  - Nothing uses a fixed text height, so 200% font scale grows entries instead of clipping them.
 */

private val MIN_TARGET = LibraryContract.MIN_TOUCH_TARGET_DP.dp
private val TRACK_HEIGHT = 3.dp
private val LEADER_GAP = 10.dp
private val MIN_TRACK = 20.dp

/** Brand row. Settings and How-to-use stay compact icon actions. */
@Composable
fun LibraryTopBar(onSettings: () -> Unit, onInstructions: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 20.dp, end = 4.dp)
            .testTag(LibraryContract.TOP_BAR_TEST_TAG),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShelfMark()
        Spacer(Modifier.width(12.dp))
        Text(
            LibraryContract.WORDMARK,
            fontFamily = FontFamily.Serif,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        LibraryIconAction(R.drawable.ic_help, LibraryContract.INSTRUCTIONS_ACTION, onInstructions)
        LibraryIconAction(R.drawable.ic_settings, LibraryContract.SETTINGS_ACTION, onSettings)
    }
}

/** Shelf heading: the section name and book count on the left, sort controls on the right. */
@Composable
fun LibraryShelfHeader(
    bookCount: Int,
    sort: LibrarySort = LibrarySort.RECENCY,
    onSortChange: (LibrarySort) -> Unit = {},
    authorOrder: LibraryAuthorOrder = LibraryAuthorOrder.LAST_NAME
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < COMPACT_SORT_WIDTH || LocalDensity.current.fontScale > COMPACT_SORT_FONT_SCALE
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    LibraryContract.SHELF_TITLE,
                    fontFamily = FontFamily.Serif,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    LibraryContract.shelfSubtitle(bookCount),
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp)
                )
            }
            if (compact) {
                SortMenu(sort, onSortChange, authorOrder)
            } else {
                SortSegments(sort, onSortChange, authorOrder)
            }
        }
    }
}

private val COMPACT_SORT_WIDTH = 340.dp
private const val COMPACT_SORT_FONT_SCALE = 1.3f
private const val OPEN_BOOK_ACTION = "Open book"
private const val REVIEW_BOOK_ACTION = "Review book"
private const val SORT_MENU_TAG = "library-sort-menu"
private const val AUTHOR_HEADING_TAG_PREFIX = "library-author:"

private val LibrarySort.tag: String
    get() = when (this) {
        LibrarySort.TITLE -> "library-sort-title"
        LibrarySort.AUTHOR -> "library-sort-author"
        LibrarySort.RECENCY -> "library-sort-recency"
    }

private val SORT_ORDER = listOf(LibrarySort.TITLE, LibrarySort.AUTHOR, LibrarySort.RECENCY)

private val LibraryAuthorOrder.spoken: String
    get() = when (this) {
        LibraryAuthorOrder.LAST_NAME -> "last name"
        LibraryAuthorOrder.FIRST_NAME -> "first name"
    }

/** Accessible state for the Author control only; the visible labels stay Title, Author, New. */
private fun sortState(option: LibrarySort, isSelected: Boolean, authorOrder: LibraryAuthorOrder): String? =
    if (option == LibrarySort.AUTHOR && isSelected) {
        "Selected, ordered by ${authorOrder.spoken}. Tap again to change order."
    } else {
        null
    }

/** Three text-only controls; the selected one is bold, primary-colored and underlined by a ledger rule. */
@Composable
private fun SortSegments(sort: LibrarySort, onSortChange: (LibrarySort) -> Unit, authorOrder: LibraryAuthorOrder) {
    Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        SORT_ORDER.forEach { option ->
            SortOption(option, option == sort, sortState(option, option == sort, authorOrder)) { onSortChange(option) }
        }
    }
}

@Composable
private fun SortOption(option: LibrarySort, isSelected: Boolean, stateText: String?, onClick: () -> Unit) {
    val rule = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .sizeIn(minWidth = MIN_TARGET, minHeight = MIN_TARGET)
            .selectable(selected = isSelected, onClick = onClick, role = Role.RadioButton)
            .testTag(option.tag)
            .semantics { stateText?.let { stateDescription = it } }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            option.label,
            fontFamily = FontFamily.Serif,
            fontSize = 15.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            color = if (isSelected) rule else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.drawBehind {
                if (isSelected) {
                    drawRect(rule, topLeft = Offset(0f, size.height + 2.dp.toPx()), size = Size(size.width, 2.dp.toPx()))
                }
            }
        )
    }
}

/** Fallback for narrow widths or large font scales: one 48dp control that opens the three choices. */
@Composable
private fun SortMenu(sort: LibrarySort, onSortChange: (LibrarySort) -> Unit, authorOrder: LibraryAuthorOrder) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .sizeIn(minWidth = MIN_TARGET, minHeight = MIN_TARGET)
                .clickable(role = Role.Button) { expanded = true }
                .testTag(SORT_MENU_TAG)
                .semantics {
                    contentDescription = if (sort == LibrarySort.AUTHOR) {
                        "Sort by Author, ${authorOrder.spoken}"
                    } else {
                        "Sort by ${sort.label}"
                    }
                }
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "${sort.label} \u25BE",
                fontFamily = FontFamily.Serif,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SORT_ORDER.forEach { option ->
                val isSelected = option == sort
                DropdownMenuItem(
                    text = { Text(option.label, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { expanded = false; onSortChange(option) },
                    modifier = Modifier.testTag(option.tag).semantics {
                        selected = isSelected
                        sortState(option, isSelected, authorOrder)?.let { stateDescription = it }
                    }
                )
            }
        }
    }
}

/** Low-emphasis explanatory copy; `emphasis` marks a live import/export outcome. */
@Composable
fun LibraryNotice(message: String, emphasis: Boolean = false) {
    Text(
        message,
        fontFamily = FontFamily.Serif,
        fontStyle = if (emphasis) FontStyle.Normal else FontStyle.Italic,
        style = MaterialTheme.typography.bodySmall,
        color = if (emphasis) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
    )
}

/**
 * Compact full-width author heading for the grouped Author view. Tapping only expands or
 * collapses the group. A thin primary rule at the leading edge marks the group that holds the
 * selected book. The chevron is decorative; state is exposed through semantics.
 */
@Composable
fun LibraryAuthorHeading(
    group: LibraryAuthorGroup,
    expanded: Boolean,
    containsSelection: Boolean,
    onToggle: () -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val count = group.books.size
    val countText = if (count == 1) "1 book" else "$count books"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MIN_TARGET)
            .clickable(
                onClickLabel = if (expanded) "Collapse" else "Expand",
                role = Role.Button,
                onClick = onToggle
            )
            .testTag(AUTHOR_HEADING_TAG_PREFIX + group.key)
            .semantics {
                heading()
                stateDescription = if (containsSelection) {
                    (if (expanded) "Expanded" else "Collapsed") + ", contains selected book"
                } else {
                    if (expanded) "Expanded" else "Collapsed"
                }
            }
            .drawBehind {
                if (containsSelection) {
                    drawRect(primary, size = Size(2.dp.toPx(), size.height))
                }
            }
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(22.dp).clearAndSetSemantics { }, contentAlignment = Alignment.CenterStart) {
            Text(
                if (expanded) "\u25BE" else "\u25B8",
                fontSize = 14.sp,
                color = if (containsSelection) primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            group.displayName,
            fontFamily = FontFamily.Serif,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (containsSelection) primary else MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            countText,
            fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Italic,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

/**
 * One ledger entry. A single tap selects it and a double tap opens it; the progress rule fills
 * the gap to the percentage. The options menu is an independent target.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryBookCard(
    book: LibraryBook,
    promoted: Boolean,
    onOpen: () -> Unit,
    onExportCanonical: (() -> Unit)?,
    onAttachBundle: (() -> Unit)?,
    onAttachAudiobook: (() -> Unit)? = null,
    selected: Boolean = false,
    onSelect: () -> Unit = {},
    onReview: () -> Unit = {}
) {
    // Only imported editions can be exported or accept a Story Bundle attachment.
    val editionId = book.editionId
    val export = if (editionId == null) null else onExportCanonical
    val attach = if (editionId == null) null else onAttachBundle
    val selectedTint = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
    val selectedRule = MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onSelect,
                onDoubleClick = onOpen,
                onLongClickLabel = REVIEW_BOOK_ACTION,
                onLongClick = onReview
            )
            .testTag(if (promoted) LibraryContract.CONTINUE_TEST_TAG else LibraryContract.cardTestTag(book.bookId))
            .semantics {
                this.selected = selected
                customActions = listOf(
                    CustomAccessibilityAction(OPEN_BOOK_ACTION) { onOpen(); true },
                    CustomAccessibilityAction(REVIEW_BOOK_ACTION) { onReview(); true }
                )
            }
            .drawBehind {
                if (selected) {
                    drawRect(selectedTint)
                    drawRect(selectedRule, size = Size(3.dp.toPx(), size.height))
                }
            }
            .padding(horizontal = 20.dp)
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        if (promoted) {
            Text(
                LibraryContract.CONTINUE_EYEBROW,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 10.dp)
            )
        }
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                LedgerLeaderRow(
                    modifier = Modifier.fillMaxWidth(),
                    title = {
                        // No size modifier on this Box: its height arrives as a min constraint from
                        // LedgerLeaderRow. A heightIn here would sit outside the semantics modifiers,
                        // and the tagged node would then report the bare text height to bounds
                        // assertions instead of the touch target it actually occupies.
                        Box(
                            Modifier
                                .testTag(LibraryContract.titleTestTag(book.bookId))
                                .semantics { contentDescription = book.cardDescription },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                book.title,
                                fontFamily = FontFamily.Serif,
                                fontSize = if (promoted) 21.sp else 17.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    track = {
                        ProgressTrack(
                            book.progressFraction,
                            Modifier.testTag(LibraryContract.progressTestTag(book.bookId))
                        )
                    },
                    value = {
                        Text(
                            "${book.progressPercent}%",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (book.started) FontWeight.Bold else FontWeight.Normal,
                            color = if (book.started) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                )
                Text(
                    book.authorLabel,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            BookOptionsMenu(book, export, attach, if (editionId == null) null else onAttachAudiobook)
        }
    }
}

/**
 * Pinned bottom action. A flush band under a hairline rather than a bordered button, and the
 * only text inside is the exact `Import book` marker; the plus glyph is drawn, not typed.
 */
@Composable
fun LibraryImportBar(onImport: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MIN_TARGET)
                .clickable(onClick = onImport)
                .testTag(LibraryContract.IMPORT_TEST_TAG)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlusGlyph()
            Spacer(Modifier.width(12.dp))
            Text(
                LibraryContract.IMPORT_BOOK,
                fontFamily = FontFamily.Serif,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/**
 * Title, then a rule that stretches across exactly the space left over, then the value.
 *
 * A plain weighted Row cannot do this: weights split the free space up front, so the rule would
 * keep a constant width no matter how long the title is. Measuring in order (value, then title
 * against what remains, then the rule against the true leftover) is what makes the rule read as
 * a leader running from the end of the title to the number.
 */
@Composable
private fun LedgerLeaderRow(
    modifier: Modifier = Modifier,
    title: @Composable () -> Unit,
    track: @Composable () -> Unit,
    value: @Composable () -> Unit
) {
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.layoutId(TITLE_ID), propagateMinConstraints = true) { title() }
            Box(Modifier.layoutId(TRACK_ID)) { track() }
            Box(Modifier.layoutId(VALUE_ID)) { value() }
        }
    ) { measurables, constraints ->
        val total = constraints.maxWidth
        val gap = LEADER_GAP.roundToPx()
        val loose = Constraints(maxWidth = total)

        val value = measurables.first { it.layoutId == VALUE_ID }.measure(loose)
        val titleCeiling = (total - value.width - gap * 2 - MIN_TRACK.roundToPx()).coerceAtLeast(0)
        val title = measurables.first { it.layoutId == TITLE_ID }
            .measure(Constraints(maxWidth = titleCeiling, minHeight = MIN_TARGET.roundToPx()))
        val trackWidth = (total - value.width - title.width - gap * 2).coerceAtLeast(0)
        val track = measurables.first { it.layoutId == TRACK_ID }
            .measure(Constraints.fixedWidth(trackWidth))

        val height = maxOf(title.height, value.height, track.height)
        layout(total, height) {
            title.placeRelative(0, (height - title.height) / 2)
            track.placeRelative(title.width + gap, (height - track.height) / 2)
            value.placeRelative(total - value.width, (height - value.height) / 2)
        }
    }
}

private const val TITLE_ID = "ledger-title"
private const val TRACK_ID = "ledger-track"
private const val VALUE_ID = "ledger-value"

@Composable
private fun BookOptionsMenu(
    book: LibraryBook,
    onExportCanonical: (() -> Unit)?,
    onAttachBundle: (() -> Unit)?,
    onAttachAudiobook: (() -> Unit)?
) {
    var expanded by remember(book.bookId) { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier
                .sizeIn(minWidth = MIN_TARGET, minHeight = MIN_TARGET)
                .semantics { contentDescription = LibraryContract.optionsDescription(book.bookId) }
        ) {
            Icon(
                painterResource(R.drawable.ic_reader_more),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(book.bibleLabel) },
                onClick = {},
                enabled = false
            )
            val editionId = book.editionId
            if (editionId != null) {
                onExportCanonical?.let { action ->
                    DropdownMenuItem(
                        text = { Text(LibraryContract.EXPORT_LABEL) },
                        onClick = { expanded = false; action() },
                        modifier = Modifier.semantics {
                            contentDescription = LibraryContract.exportDescription(editionId)
                        }
                    )
                }
                onAttachBundle?.let { action ->
                    DropdownMenuItem(
                        text = { Text(LibraryContract.ATTACH_LABEL) },
                        onClick = { expanded = false; action() },
                        modifier = Modifier.semantics {
                            contentDescription = LibraryContract.attachDescription(editionId)
                        }
                    )
                }
                onAttachAudiobook?.let { action ->
                    DropdownMenuItem(
                        text = { Text(LibraryContract.ATTACH_AUDIOBOOK_LABEL) },
                        onClick = { expanded = false; action() },
                        modifier = Modifier.semantics {
                            contentDescription = LibraryContract.attachAudiobookDescription(editionId)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProgressTrack(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(TRACK_HEIGHT)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            }
    ) {
        if (fraction > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

@Composable
private fun LibraryIconAction(icon: Int, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .sizeIn(minWidth = MIN_TARGET, minHeight = MIN_TARGET)
            .semantics { contentDescription = label }
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Three shelved spines, drawn rather than iconised so the wordmark carries no stray text node. */
@Composable
private fun ShelfMark() {
    val primary = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier.height(22.dp).clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Box(Modifier.width(4.dp).height(22.dp).background(primary))
        Box(Modifier.width(4.dp).height(15.dp).background(primary.copy(alpha = 0.7f)))
        Box(Modifier.width(4.dp).height(19.dp).background(primary.copy(alpha = 0.45f)))
    }
}

@Composable
private fun PlusGlyph() {
    val primary = MaterialTheme.colorScheme.primary
    Box(Modifier.size(16.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Box(Modifier.width(16.dp).height(2.dp).background(primary))
        Box(Modifier.width(2.dp).height(16.dp).background(primary))
    }
}
