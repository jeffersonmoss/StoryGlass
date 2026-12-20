package com.storyglass.narration.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyglass.narration.R
import com.storyglass.narration.importer.PageIndex
import com.storyglass.narration.playback.NarrationOutputState
import com.storyglass.narration.ui.theme.ThemeMode
import com.storyglass.narration.voice.InstalledVoiceIdentity

object ReaderChromeDimensions {
    const val TOP_CLEARANCE_DP = 6
    const val TOP_ROW_DP = 48
    const val BOTTOM_ROW_DP = 56
}

object ReaderControlContrastContract {
    const val STANDARD_ICON_ROLE = "onBackground"
    const val ACTIVE_ICON_ROLE = "primary"
    const val PRIMARY_VOICE_CONTENT_ROLE = "onSecondaryContainer"
    const val BACKUP_VOICE_CONTENT_ROLE = "onSurfaceVariant"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ReaderChrome(
    readerTitle: String, bookTitle: String, playing: Boolean, bookmarked: Boolean, followSuspended: Boolean,
    progressLabel: String, progressContentDescription: String, onProgressDisplayTap: () -> Unit,
    textScalePercent: Int, onPreviousSentence: () -> Unit, onPlayPause: () -> Unit,
    onBackToPlayback: () -> Unit, onBookmark: () -> Unit, onAsk: () -> Unit,
    onScaleDown: () -> Unit, onScaleUp: () -> Unit, onScaleReset: () -> Unit,
    installedVoices: List<InstalledVoiceIdentity>, selectedVoice: InstalledVoiceIdentity?, voiceMessage: String,
    onPreviewVoice: (InstalledVoiceIdentity) -> Unit, onSelectVoice: (InstalledVoiceIdentity) -> Unit,
    narrationSource: ReaderNarrationSource, androidNarratorAvailable: Boolean, audiobookAvailable: Boolean,
    narrationSourceSwitching: Boolean, narrationSourceMessage: String?,
    onNarrationSource: (ReaderNarrationSource) -> Unit,
    onPreviousWord: () -> Unit, onNextWord: () -> Unit,
    canonicalText: String, currentOffset: Int, pageIndex: PageIndex?, onLocationJump: (Int) -> Unit,
    themeMode: ThemeMode, themeSaving: Boolean, themeError: String?,
    onThemeMode: (ThemeMode) -> Unit, onClearThemeError: () -> Unit,
    speedContent: @Composable () -> Unit,
    bookmarks: List<ReaderBookmarkHistory>, sessions: List<ReaderSessionHistory>,
    onBookmarkHistoryJump: (Int) -> Unit,
    onSessionStartJump: (Int) -> Unit, onSessionCheckpointJump: (Int) -> Unit,
    onSettings: () -> Unit, onHowToUse: () -> Unit,
    onActionsOpen: () -> Unit,
    returnControlHidden: Boolean = false,
    onReturnControlHiddenChange: (Boolean) -> Unit = {},
    canNavigateBack: Boolean = false,
    canNavigateForward: Boolean = false,
    onNavigateBack: () -> Unit = {},
    onNavigateForward: () -> Unit = {},
    onDismissNarrationPosition: () -> Unit = {},
    outputState: NarrationOutputState = NarrationOutputState(),
    outputChanging: Boolean = false,
    onSpeakerOutput: (Boolean) -> Unit = {},
    keepAwake: Boolean = false,
    onKeepAwakeChange: (Boolean) -> Unit = {},
    paged: Boolean = false,
    onPagedChange: (Boolean) -> Unit = {},
    content: @Composable () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(top = ReaderChromeDimensions.TOP_CLEARANCE_DP.dp)) {
            Row(Modifier.fillMaxWidth().height(ReaderChromeDimensions.TOP_ROW_DP.dp), verticalAlignment = Alignment.CenterVertically) {
                ReaderLocationArrow("←", "Back to previous location", canNavigateBack, onNavigateBack)
                ReaderAction(R.drawable.ic_reader_more, "More reader actions", MaterialTheme.colorScheme.onBackground) {
                    onActionsOpen()
                    menuOpen = true
                }
                Text(readerTitle, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                if (bookmarked) ReaderAction(R.drawable.ic_reader_bookmark, "Bookmarked", MaterialTheme.colorScheme.primary, onBookmark)
                ReaderLocationArrow("→", "Forward to next location", canNavigateForward, onNavigateForward)
            }
        }
        ReturnToNarrationControl(
            visible = followSuspended,
            hidden = returnControlHidden,
            onHiddenChange = onReturnControlHiddenChange,
            onReturnToPlayback = onBackToPlayback,
            onDismissNarrationPosition = onDismissNarrationPosition,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            content = content
        )
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(ReaderChromeDimensions.BOTTOM_ROW_DP.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            ReaderAction(R.drawable.ic_reader_rewind, "Previous sentence", MaterialTheme.colorScheme.onBackground, onPreviousSentence)
            ReaderPlayPauseControl(playing, onPlayPause)
            ReaderProgressAction(progressLabel, progressContentDescription, onProgressDisplayTap)
            ReaderAction(if (bookmarked) R.drawable.ic_reader_bookmark else R.drawable.ic_reader_bookmark_outline,
                if (bookmarked) "Remove bookmark" else "Add bookmark",
                if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground, onBookmark)
        }
    }
    if (menuOpen) ReaderActionsSheet(
        bookTitle, textScalePercent, themeMode, themeSaving, themeError, onThemeMode, onClearThemeError,
        { menuOpen = false; onAsk() }, onScaleDown, onScaleUp, onScaleReset,
        installedVoices, selectedVoice, voiceMessage, onPreviewVoice, onSelectVoice,
        narrationSource, androidNarratorAvailable, audiobookAvailable,
        narrationSourceSwitching, narrationSourceMessage, onNarrationSource,
        onPreviousWord, onNextWord, canonicalText, currentOffset, pageIndex, onLocationJump,
        speedContent, bookmarks, sessions,
        onBookmarkHistoryJump, onSessionStartJump, onSessionCheckpointJump,
        { menuOpen = false; onSettings() }, { menuOpen = false; onHowToUse() }, { menuOpen = false },
        outputState = outputState, outputChanging = outputChanging, onSpeakerOutput = onSpeakerOutput,
        keepAwake = keepAwake, onKeepAwakeChange = onKeepAwakeChange,
        paged = paged, onPagedChange = onPagedChange
    )
}

@Composable private fun ReaderLocationArrow(
    glyph: String,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = label }
    ) {
        Text(
            glyph,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.60f else 0.38f),
            fontSize = 24.sp
        )
    }
}

@Composable private fun ReaderProgressAction(label: String, description: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.widthIn(min = 72.dp).heightIn(min = 48.dp).semantics { contentDescription = description },
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground),
        contentPadding = PaddingValues(horizontal = 4.dp)
    ) {
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium, overflow = TextOverflow.Ellipsis)
    }
}

@Composable internal fun ReaderAction(icon: Int, label: String, tint: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .semantics { contentDescription = label }) {
        Icon(painterResource(icon), contentDescription = null, tint = tint)
    }
}
