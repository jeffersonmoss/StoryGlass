package com.storyglass.narration.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.storyglass.narration.importer.PageIndex
import com.storyglass.narration.playback.NarrationOutputState
import com.storyglass.narration.ui.theme.ThemeMode
import com.storyglass.narration.voice.InstalledVoiceFamilies
import com.storyglass.narration.voice.InstalledVoiceFamily
import com.storyglass.narration.voice.InstalledVoiceIdentity

object ReaderActionsContract {
    val sections = listOf("Ask", "Appearance", "Text size", "Narration", "Playback and position", "Find and go to", "Library and help")
    val utilities = listOf("Find or go to", "Bookmarks", "Recent sessions", "Settings", "How to use")
    const val SIZE_STEPS = 7
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ReaderActionsSheet(
    title: String,
    textScalePercent: Int,
    themeMode: ThemeMode,
    themeSaving: Boolean,
    themeError: String?,
    onThemeMode: (ThemeMode) -> Unit,
    onClearThemeError: () -> Unit,
    onAsk: () -> Unit,
    onScaleDown: () -> Unit,
    onScaleUp: () -> Unit,
    onScaleReset: () -> Unit,
    installedVoices: List<InstalledVoiceIdentity>,
    selectedVoice: InstalledVoiceIdentity?,
    voiceMessage: String,
    onPreviewVoice: (InstalledVoiceIdentity) -> Unit,
    onSelectVoice: (InstalledVoiceIdentity) -> Unit,
    narrationSource: ReaderNarrationSource,
    androidNarratorAvailable: Boolean,
    audiobookAvailable: Boolean,
    narrationSourceSwitching: Boolean,
    narrationSourceMessage: String?,
    onNarrationSource: (ReaderNarrationSource) -> Unit,
    onPreviousWord: () -> Unit,
    onNextWord: () -> Unit,
    canonicalText: String,
    currentOffset: Int,
    pageIndex: PageIndex?,
    onLocationJump: (Int) -> Unit,
    speedContent: @Composable () -> Unit,
    bookmarks: List<ReaderBookmarkHistory>,
    sessions: List<ReaderSessionHistory>,
    onBookmarkHistoryJump: (Int) -> Unit,
    onSessionStartJump: (Int) -> Unit,
    onSessionCheckpointJump: (Int) -> Unit,
    onSettings: () -> Unit,
    onHowToUse: () -> Unit,
    onDismiss: () -> Unit,
    outputState: NarrationOutputState = NarrationOutputState(),
    outputChanging: Boolean = false,
    onSpeakerOutput: (Boolean) -> Unit = {},
    keepAwake: Boolean = false,
    onKeepAwakeChange: (Boolean) -> Unit = {},
    paged: Boolean = false,
    onPagedChange: (Boolean) -> Unit = {}
) {
    var expandedUtility by remember { mutableStateOf<String?>(null) }
    var voiceFamilyKey by remember { mutableStateOf<String?>(null) }
    val voiceFamilies = remember(installedVoices, selectedVoice) {
        InstalledVoiceFamilies.from(installedVoices, selectedVoice)
    }
    BackHandler(enabled = voiceFamilyKey != null || expandedUtility != null) {
        if (voiceFamilyKey != null) voiceFamilyKey = null else expandedUtility = null
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
    ) {
        if (voiceFamilyKey != null) {
            voiceFamilies.firstOrNull { it.key == voiceFamilyKey }?.let { family ->
                ReaderVoiceFamilySubpage(
                    family = family,
                    selectedVoice = selectedVoice,
                    onBack = { voiceFamilyKey = null },
                    onDone = onDismiss,
                    onPreview = onPreviewVoice,
                    onSelect = onSelectVoice
                )
            }
        } else if (expandedUtility == "Voice families") {
            ReaderVoiceFamiliesSubpage(
                families = voiceFamilies,
                selectedVoice = selectedVoice,
                message = voiceMessage,
                onBack = { expandedUtility = null },
                onDone = onDismiss,
                onPreview = onPreviewVoice,
                onSelect = onSelectVoice,
                onOpenFamily = { voiceFamilyKey = it }
            )
        } else if (expandedUtility == "Find or go to") {
            ReaderFindSubpage(
                canonicalText = canonicalText,
                currentOffset = currentOffset,
                pageIndex = pageIndex,
                onBack = { expandedUtility = null },
                onDone = onDismiss,
                onJump = { offset -> onLocationJump(offset); onDismiss() }
            )
        } else if (expandedUtility == "Recent sessions") {
            ReaderSessionHistorySubpage(
                sourceSessions = sessions,
                sessionRows = ReaderHistoryPresentation.sessionRows(sessions, canonicalLength = canonicalText.length),
                pageIndex = pageIndex,
                onBack = { expandedUtility = null },
                onDone = onDismiss,
                onStartJump = { offset -> ReaderHistoryNavigation.activate(offset, onSessionStartJump, onDismiss) },
                onCheckpointJump = { offset -> ReaderHistoryNavigation.activate(offset, onSessionCheckpointJump, onDismiss) }
            )
        } else if (expandedUtility != null) {
            ReaderHistorySubpage(
                title = "Bookmarks",
                countLabel = bookmarks.size.toString(),
                emptyLabel = "No bookmarks yet",
                rows = ReaderHistoryPresentation.bookmarkRows(bookmarks),
                tagPrefix = "history-bookmark",
                onBack = { expandedUtility = null },
                onDone = onDismiss,
                onJump = { offset -> ReaderHistoryNavigation.activate(offset, onBookmarkHistoryJump, onDismiss) }
            )
        } else {
            val summary = ReaderPositionPresentation.summary(currentOffset, canonicalText.length, pageIndex)
            val fraction = ReaderConsoleMetrics.fraction(currentOffset, canonicalText.length)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
                    ) { Text("Done") }
                }

                Surface(
                    onClick = onAsk,
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 52.dp).testTag("reader-ask"),
                    shape = RectangleShape,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Row(
                        Modifier.padding(horizontal = 20.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Ask about this book",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(summary.percentage, style = MaterialTheme.typography.labelMedium)
                    }
                }

                ConsoleBlock {
                    ConsoleLabelRow("Text size") {
                        Text(
                            "$textScalePercent%",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (textScalePercent != ReaderTextScaleStore.DEFAULT) {
                            TextButton(
                                onClick = onScaleReset,
                                modifier = Modifier.sizeIn(minHeight = 44.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
                            ) { Text("Reset", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ConsoleGlyphButton("\u2212", "Smaller text", textScalePercent > ReaderTextScaleStore.MIN, onScaleDown)
                        ConsoleHairline()
                        Box(
                            Modifier.weight(1f)
                                .height(ReaderConsoleMetrics.SAMPLE_BAND.dp)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                ReaderConsoleMetrics.SAMPLE,
                                fontSize = ReaderConsoleMetrics.sampleSize(textScalePercent).sp,
                                lineHeight = ReaderConsoleMetrics.sampleLineHeight(textScalePercent).sp,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = ReaderConsoleMetrics.sampleLines(textScalePercent),
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("reader-text-size-sample")
                            )
                        }
                        ConsoleHairline()
                        ConsoleGlyphButton("+", "Larger text", textScalePercent < ReaderTextScaleStore.MAX, onScaleUp)
                    }
                }

                ConsoleBlock {
                    ConsoleLabelRow("Narration") {
                        Text(
                            when {
                                audiobookAvailable -> "audiobook attached"
                                narrationSourceSwitching -> "loading narration…"
                                else -> "no audiobook attached"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    ConsoleSlider(
                        firstLabel = "Android voice",
                        secondLabel = "Audiobook",
                        firstSelected = narrationSource == ReaderNarrationSource.ANDROID_VOICE,
                        firstEnabled = androidNarratorAvailable && !narrationSourceSwitching,
                        secondEnabled = audiobookAvailable && !narrationSourceSwitching,
                        firstTag = "reader-narration-android_voice",
                        secondTag = "reader-narration-audiobook",
                        onFirst = { onNarrationSource(ReaderNarrationSource.ANDROID_VOICE) },
                        onSecond = { onNarrationSource(ReaderNarrationSource.AUDIOBOOK) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (narrationSource == ReaderNarrationSource.ANDROID_VOICE) {
                        Surface(
                            onClick = { expandedUtility = "Voice families" },
                            enabled = installedVoices.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 52.dp).testTag("reader-voice-families"),
                            shape = RectangleShape,
                            color = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ) {
                            Row(
                                Modifier.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    selectedVoice?.let(InstalledVoiceFamilies::displayName)
                                        ?: if (voiceMessage == "Installed voices loading") "Loading installed voices\u2026" else voiceMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    if (voiceFamilies.isEmpty()) "No local voices available"
                                    else "Browse ${voiceFamilies.size} voice families",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    } else {
                        Text(
                            "Attached audiobook",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 14.dp)
                        )
                    }
                    speedContent()
                    ReaderAudioOutputControl(outputState, outputChanging, onSpeakerOutput, keepAwake, onKeepAwakeChange)
                    if (!androidNarratorAvailable) {
                        Text(
                            "Android narrator unavailable",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (narrationSourceSwitching) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("reader-narration-source-loading"))
                    } else if (narrationSourceMessage != null) {
                        Text(narrationSourceMessage, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }

                ConsoleBlock {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ConsoleLabel("Appearance")
                        Spacer(Modifier.weight(1f))
                        ConsoleSlider(
                            firstLabel = "Dark",
                            secondLabel = "Light",
                            firstSelected = themeMode == ThemeMode.DARK,
                            firstEnabled = !themeSaving,
                            secondEnabled = !themeSaving,
                            firstTag = "reader-theme-dark",
                            secondTag = "reader-theme-light",
                            onFirst = { onThemeMode(ThemeMode.DARK) },
                            onSecond = { onThemeMode(ThemeMode.LIGHT) },
                            modifier = Modifier.width(164.dp)
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        ConsoleLabel("Layout")
                        Spacer(Modifier.weight(1f))
                        ConsoleSlider(
                            firstLabel = "Scroll", secondLabel = "Pages", firstSelected = !paged,
                            firstEnabled = true, secondEnabled = true,
                            firstTag = "reader-layout-scroll", secondTag = "reader-layout-pages",
                            onFirst = { onPagedChange(false) }, onSecond = { onPagedChange(true) },
                            modifier = Modifier.width(164.dp)
                        )
                    }
                    if (themeError != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(themeError, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = onClearThemeError, modifier = Modifier.sizeIn(minHeight = 44.dp)) { Text("Dismiss") }
                        }
                    }
                }

                ConsoleBlock {
                    ConsoleLabelRow("Position") {
                        Text(
                            summary.location,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("reader-location-total")
                        )
                    }
                    Box(
                        Modifier.fillMaxWidth().height(3.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Box(
                            Modifier.fillMaxWidth(fraction).fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                    Text(
                        listOfNotNull(summary.page, summary.percentage).joinToString("  \u00b7  "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("reader-page-percent")
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Surface(
                    onClick = { expandedUtility = "Find or go to" },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 52.dp).testTag("reader-find-go-to"),
                    shape = RectangleShape,
                    color = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    Text(
                        "Search text or choose a location",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 13.dp)
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    ConsoleUtility("Bookmarks", bookmarks.size.toString(), Modifier.weight(1f)) { expandedUtility = "Bookmarks" }
                    ConsoleHairline()
                    ConsoleUtility("Reading history", sessions.size.toString(), Modifier.weight(1f)) { expandedUtility = "Recent sessions" }
                    ConsoleHairline()
                    ConsoleUtility("Settings", null, Modifier.weight(1f), onSettings)
                    ConsoleHairline()
                    ConsoleUtility("How to use", null, Modifier.weight(1f), onHowToUse)
                }
            }
        }
    }
}

@Composable internal fun ReaderAudioOutputControl(
    state: NarrationOutputState,
    changing: Boolean,
    onSpeakerOutput: (Boolean) -> Unit,
    keepAwake: Boolean = false,
    onKeepAwakeChange: (Boolean) -> Unit = {}
) {
    val enabled = !changing && (state.available || state.speaker)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ReaderOptionSwitch("Play out loud", state.speaker, enabled, "reader-play-out-loud", onSpeakerOutput, Modifier.weight(1f))
        ReaderOptionSwitch("Keep awake", keepAwake, true, "reader-keep-awake", onKeepAwakeChange, Modifier.weight(1f))
    }
    Text(
        when {
            changing -> "Changing audio output…"
            state.speaker -> "Narration through the phone speaker"
            else -> "Use the normal audio output"
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    state.message?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable private fun ReaderOptionSwitch(
    label: String, checked: Boolean, enabled: Boolean, tag: String,
    onChange: (Boolean) -> Unit, modifier: Modifier
) {
    Row(
        modifier.heightIn(min = 48.dp).testTag(tag)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable private fun ReaderVoiceFamiliesSubpage(
    families: List<InstalledVoiceFamily>,
    selectedVoice: InstalledVoiceIdentity?,
    message: String,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onPreview: (InstalledVoiceIdentity) -> Unit,
    onSelect: (InstalledVoiceIdentity) -> Unit,
    onOpenFamily: (String) -> Unit
) {
    VoiceSubpageFrame(
        title = "Voice families",
        subtitle = if (families.isEmpty()) message else "One representative from each local voice family",
        onBack = onBack,
        onDone = onDone
    ) {
        items(families, key = { it.key }) { family ->
            VoiceChoiceRow(
                title = family.label,
                identity = family.representative,
                selected = family.representative == selectedVoice,
                detail = if (family.members.size == 1) "Only installed option" else "${family.members.size} installed options",
                onPreview = { onPreview(family.representative) },
                onSelect = { onSelect(family.representative) },
                onMore = if (family.members.size > 1) ({ onOpenFamily(family.key) }) else null
            )
        }
    }
}

@Composable private fun ReaderVoiceFamilySubpage(
    family: InstalledVoiceFamily,
    selectedVoice: InstalledVoiceIdentity?,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onPreview: (InstalledVoiceIdentity) -> Unit,
    onSelect: (InstalledVoiceIdentity) -> Unit
) {
    VoiceSubpageFrame(
        title = family.label,
        subtitle = "${family.members.size} sibling ${if (family.members.size == 1) "voice" else "voices"}",
        onBack = onBack,
        onDone = onDone
    ) {
        items(family.members, key = { it.stableKey }) { voice ->
            VoiceChoiceRow(
                title = if (voice == selectedVoice) "Current voice" else "Voice option",
                identity = voice,
                selected = voice == selectedVoice,
                detail = null,
                onPreview = { onPreview(voice) },
                onSelect = { onSelect(voice) },
                onMore = null
            )
        }
    }
}

@Composable private fun VoiceSubpageFrame(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    onDone: () -> Unit,
    content: LazyListScope.() -> Unit
) {
    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.92f).navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Back") }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onDone, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Done") }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).testTag("reader-voice-list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable private fun VoiceChoiceRow(
    title: String,
    identity: InstalledVoiceIdentity,
    selected: Boolean,
    detail: String?,
    onPreview: () -> Unit,
    onSelect: () -> Unit,
    onMore: (() -> Unit)?
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(8.dp),
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
        modifier = Modifier.fillMaxWidth().testTag("reader-voice-${identity.digest.take(12)}")
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Bold)
                    Text(InstalledVoiceFamilies.displayName(identity), style = MaterialTheme.typography.bodySmall)
                    detail?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                }
                if (selected) Text("SELECTED", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                onMore?.let {
                    TextButton(onClick = it, Modifier.sizeIn(minHeight = 48.dp)) { Text("See siblings") }
                }
                TextButton(onClick = onPreview, Modifier.sizeIn(minHeight = 48.dp)) { Text("Play sample") }
                if (!selected) TextButton(onClick = onSelect, Modifier.sizeIn(minHeight = 48.dp)) { Text("Use") }
            }
        }
    }
}

@Composable private fun ReaderFindSubpage(
    canonicalText: String,
    currentOffset: Int,
    pageIndex: PageIndex?,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onJump: (Int) -> Unit
) {
    var locationInput by remember(currentOffset) { mutableStateOf(currentOffset.toString()) }
    var pageInput by remember(currentOffset, pageIndex) {
        mutableStateOf(pageIndex?.at(currentOffset)?.label.orEmpty())
    }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(ReaderSearchResults(emptyList(), false)) }
    var navigationError by remember { mutableStateOf<String?>(null) }
    val positionSummary = ReaderPositionPresentation.summary(currentOffset, canonicalText.length, pageIndex)

    fun search() {
        results = ReaderBookSearch.find(canonicalText, query)
        navigationError = if (query.isNotBlank() && results.matches.isEmpty()) "No matches" else null
    }

    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Back") }
            Column(Modifier.weight(1f)) {
                Text("Find or go to", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(
                    listOfNotNull(positionSummary.location, positionSummary.page, positionSummary.percentage)
                        .joinToString("  ·  "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onDone, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Done") }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = locationInput,
                onValueChange = { locationInput = it; navigationError = null },
                label = { Text("Location") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    ReaderDirectNavigation.location(locationInput, canonicalText.length)?.let(onJump)
                        ?: run { navigationError = "Enter a location from 0 to ${canonicalText.length}" }
                }),
                modifier = Modifier.weight(1f).testTag("reader-location-input")
            )
            Button(onClick = {
                ReaderDirectNavigation.location(locationInput, canonicalText.length)?.let(onJump)
                    ?: run { navigationError = "Enter a location from 0 to ${canonicalText.length}" }
            }, modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("reader-location-go")) { Text("Go") }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = pageInput,
                onValueChange = { pageInput = it; navigationError = null },
                label = { Text("Page") },
                supportingText = { Text("Estimated at 344 words per page") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    ReaderDirectNavigation.page(pageInput, pageIndex)?.let(onJump)
                        ?: run { navigationError = "Enter a page from 1 to ${pageIndex?.pages?.size ?: 1}" }
                }),
                modifier = Modifier.weight(1f).testTag("reader-page-input")
            )
            Button(onClick = {
                ReaderDirectNavigation.page(pageInput, pageIndex)?.let(onJump)
                    ?: run { navigationError = "Enter a page from 1 to ${pageIndex?.pages?.size ?: 1}" }
            }, enabled = pageIndex != null,
                modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("reader-page-go")) { Text("Go") }
        }

        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; navigationError = null },
                label = { Text("Find a word or phrase") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                modifier = Modifier.weight(1f).testTag("reader-search-input")
            )
            Button(onClick = { search() }, enabled = query.isNotBlank(), modifier = Modifier.sizeIn(minHeight = 48.dp)) {
                Text("Find")
            }
        }
        navigationError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
        if (results.matches.isNotEmpty()) {
            Text(
                if (results.truncated) "${results.matches.size}+ matches" else "${results.matches.size} matches",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(vertical = 8.dp)
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(results.matches, key = { "${it.canonicalOffset}-${it.endExclusive}" }) { match ->
                    val page = pageIndex?.at(match.canonicalOffset)?.label
                    Surface(
                        onClick = { onJump(match.canonicalOffset) },
                        modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp)
                            .testTag("reader-search-result-${match.canonicalOffset}"),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(match.snippet, maxLines = 3, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Location ${String.format(java.util.Locale.US, "%,d", match.canonicalOffset)}" +
                                    page?.let { "  ·  Page $it" }.orEmpty(),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        } else Spacer(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun ReaderSessionHistorySubpage(
    sourceSessions: List<ReaderSessionHistory>,
    sessionRows: List<ReaderSessionHistoryRow>,
    pageIndex: PageIndex?,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onStartJump: (Int) -> Unit,
    onCheckpointJump: (Int) -> Unit
) {
    var expandedSessions by remember { mutableStateOf(setOf<String>()) }
    val furthestOffset = sourceSessions.mapNotNull(ReaderSessionHistory::furthestExploredCanonicalOffset).maxOrNull()
    val furthestPage = furthestOffset?.let { positionLabel(pageIndex, it) } ?: "—"
    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.88f).imePadding().navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Back") }
            Column(Modifier.weight(1f)) {
                Text("Reading history", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
            }
            TextButton(onClick = onDone, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Done") }
        }
        PositionHistoryValue(
            label = "Furthest explored",
            value = furthestPage,
            onClick = { furthestOffset?.let(onCheckpointJump) },
            onJump = furthestOffset?.let { offset -> ({ onCheckpointJump(offset) }) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reading-history-furthest")
                .padding(horizontal = 4.dp)
        )
        if (sessionRows.isEmpty()) {
            Text("No reading history", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
        } else LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(sessionRows, key = ReaderSessionHistoryRow::stableId) { row ->
                val source = sourceSessions.firstOrNull { it.stableId == row.stableId }
                val expanded = row.stableId in expandedSessions
                val toggle = { expandedSessions = if (expanded) expandedSessions - row.stableId else expandedSessions + row.stableId }
                val startLabel = positionLabel(pageIndex, row.startCanonicalOffset)
                val endLabel = row.endCanonicalOffset?.let { positionLabel(pageIndex, it) } ?: "End unknown"
                val timeLabel = source?.let(::sessionTimeRange) ?: "${row.startedAt} – ${row.checkpointAt}"
                Column(
                    Modifier.fillMaxWidth().semantics {
                        contentDescription = row.semantics
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                        customActions = listOf(CustomAccessibilityAction(
                            if (expanded) "Collapse ${row.headline}" else "Expand ${row.headline}"
                        ) { toggle(); true })
                    }
                ) {
                    Column(
                        Modifier.fillMaxWidth().combinedClickable(
                            role = Role.Button,
                            onClick = toggle,
                            onLongClickLabel = "Expand ${row.headline}",
                            onLongClick = toggle
                        )
                            .testTag("history-session-${row.stableId}-row")
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(timeLabel, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PositionHistoryChip(
                                label = startLabel,
                                longClickLabel = positionJumpLabel(startLabel),
                                onClick = { onStartJump(row.startCanonicalOffset) },
                                onJump = { onStartJump(row.startCanonicalOffset) },
                                modifier = Modifier.testTag("history-session-${row.stableId}-start")
                            )
                            PositionHistoryChip(
                                label = endLabel,
                                longClickLabel = row.endCanonicalOffset?.let { positionJumpLabel(endLabel) },
                                onClick = row.endCanonicalOffset?.let { offset -> ({ onCheckpointJump(offset) }) } ?: toggle,
                                onJump = row.endCanonicalOffset?.let { offset -> ({ onCheckpointJump(offset) }) },
                                modifier = Modifier.testTag("history-session-${row.stableId}-checkpoint")
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = expanded,
                        enter = expandVertically(animationSpec = tween(150)),
                        exit = shrinkVertically(animationSpec = tween(150))
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, bottom = 4.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            row.furthestExploredCanonicalOffset?.let { offset ->
                                PositionHistoryValue(
                                    "Furthest explored", positionLabel(pageIndex, offset), { onCheckpointJump(offset) },
                                    onJump = { onCheckpointJump(offset) }
                                )
                            }
                            row.narrationCanonicalOffset?.let { offset ->
                                PositionHistoryValue(
                                    "Narration ended", positionLabel(pageIndex, offset), { onCheckpointJump(offset) },
                                    onJump = { onCheckpointJump(offset) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun PositionHistoryChip(
    label: String,
    longClickLabel: String?,
    onClick: () -> Unit,
    onJump: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.heightIn(min = 48.dp).combinedClickable(
            role = Role.Button,
            onClick = onClick,
            onLongClickLabel = longClickLabel,
            onLongClick = onJump
        ).semantics {
            contentDescription = label
            if (onJump != null && longClickLabel != null) {
                customActions = listOf(CustomAccessibilityAction(longClickLabel) { onJump(); true })
            }
        },
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Box(Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun PositionHistoryValue(
    label: String,
    value: String,
    onClick: () -> Unit,
    onJump: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Row(
        modifier.heightIn(min = 48.dp).combinedClickable(
            role = Role.Button,
            onClick = onClick,
            onLongClickLabel = onJump?.let { positionJumpLabel(value) },
            onLongClick = onJump
        ).semantics {
            contentDescription = "$label, $value"
            onJump?.let { jump ->
                customActions = listOf(CustomAccessibilityAction(positionJumpLabel(value)) { jump(); true })
            }
        },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

private fun positionLabel(pageIndex: PageIndex?, canonicalOffset: Int): String =
    pageIndex?.at(canonicalOffset)?.label?.let { "p. $it" } ?: "Location $canonicalOffset"

private fun positionJumpLabel(position: String): String =
    if (position.startsWith("p. ")) "Jump to page ${position.removePrefix("p. ")}" else "Jump to $position"

private fun sessionTimeRange(session: ReaderSessionHistory): String {
    val date = SimpleDateFormat("MMM d", Locale.getDefault())
    val time = SimpleDateFormat("h:mm a", Locale.getDefault())
    val startDate = date.format(Date(session.startedAtEpochMs))
    val startTime = time.format(Date(session.startedAtEpochMs))
    if (session.active) return "$startDate, $startTime – Now"
    val endMs = session.endedAtEpochMs ?: session.lastCheckpointAtEpochMs
    val endDate = date.format(Date(endMs))
    val endTime = time.format(Date(endMs))
    return if (startDate == endDate) "$startDate, $startTime – $endTime"
    else "$startDate, $startTime – $endDate, $endTime"
}

@Composable private fun ReaderHistorySubpage(
    title: String,
    countLabel: String,
    emptyLabel: String,
    rows: List<ReaderHistoryRow>,
    tagPrefix: String,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onJump: (Int) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.88f).imePadding().navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Back") }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(countLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onDone, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Done") }
        }
        if (rows.isEmpty()) {
            Text(emptyLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
        } else LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = ReaderHistoryRow::stableId) { row ->
                OutlinedButton(
                    onClick = { onJump(row.canonicalOffset) },
                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp)
                        .testTag("$tagPrefix-${row.stableId}")
                        .semantics { contentDescription = row.semantics },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(row.headline, fontWeight = FontWeight.Bold)
                        Text(row.timestamp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Position ${row.canonicalOffset}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/**
 * Console shell primitives. Every block is a hairline-separated band rather than a card, and
 * the only filled surfaces on the panel are the Ask band and a selected slider segment.
 */
object ReaderConsoleMetrics {
    const val SAMPLE = "This is your reading size."
    private const val BODY_SP = 18f
    private const val LINE_SP = 27f

    /** Mirrors CanonicalTextViewport so the sample is the exact size the page will render at. */
    fun sampleSize(percent: Int): Float = BODY_SP * ReaderTextScaleStore.normalize(percent) / 100f

    fun sampleLineHeight(percent: Int): Float = LINE_SP * ReaderTextScaleStore.normalize(percent) / 100f

    /**
     * The sample band keeps one height at every scale, so the panel is exactly as tall at 200% as
     * it is at 75% and never starts scrolling. What varies is how many lines fit: two at the sizes
     * people actually read at, one once the glyphs are large enough that a single line already
     * answers the only question the sample is there to answer.
     */
    const val SAMPLE_BAND = 78f
    private const val BAND_TEXT_DP = 66f
    fun sampleLines(percent: Int): Int =
        (BAND_TEXT_DP / sampleLineHeight(percent)).toInt().coerceIn(1, 2)

    fun fraction(currentOffset: Int, canonicalLength: Int): Float {
        if (canonicalLength <= 0) return 0f
        return (currentOffset.toFloat() / canonicalLength.toFloat()).coerceIn(0f, 1f)
    }
}

@Composable private fun ConsoleBlock(content: @Composable ColumnScope.() -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content
    )
}

@Composable private fun ConsoleLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable private fun ConsoleLabelRow(label: String, trailing: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ConsoleLabel(label)
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

@Composable private fun ConsoleHairline() {
    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant))
}

@Composable private fun ConsoleGlyphButton(glyph: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = label }
    ) {
        Text(
            glyph,
            fontSize = 24.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        )
    }
}

/**
 * Two-position slider. The filled thumb animates between halves, so the control reads as one
 * switch rather than two competing buttons.
 */
@Composable private fun ConsoleSlider(
    firstLabel: String,
    secondLabel: String,
    firstSelected: Boolean,
    firstEnabled: Boolean,
    secondEnabled: Boolean,
    firstTag: String,
    secondTag: String,
    onFirst: () -> Unit,
    onSecond: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(4.dp)
    BoxWithConstraints(
        modifier
            .height(44.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), shape)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
    ) {
        val half = (maxWidth - 6.dp) / 2
        val thumb by animateDpAsState(if (firstSelected) 0.dp else half, label = "consoleSliderThumb")
        Box(
            Modifier.padding(3.dp).offset(x = thumb).width(half).height(36.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
        )
        Row(Modifier.matchParentSize()) {
            ConsoleSliderCell(firstLabel, firstSelected, firstEnabled, firstTag, onFirst, Modifier.weight(1f))
            ConsoleSliderCell(secondLabel, !firstSelected, secondEnabled, secondTag, onSecond, Modifier.weight(1f))
        }
    }
}

@Composable private fun ConsoleSliderCell(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier
) {
    Box(
        modifier
            .fillMaxHeight()
            .testTag(tag)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = when {
                selected -> MaterialTheme.colorScheme.onPrimary
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable private fun ConsoleUtility(
    label: String,
    count: String?,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.sizeIn(minHeight = 56.dp),
        shape = RectangleShape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (count != null) {
                Text(
                    count,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
