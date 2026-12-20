package com.storyglass.narration.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.ImeAction
import com.storyglass.narration.models.ModelDefinition
import com.storyglass.narration.persistence.ChatTurnEntity
import kotlinx.coroutines.launch
import com.storyglass.narration.providers.ProviderPipelineException

private data class FailedChatAttempt(
    val prompt: String,
    val key: ConversationKey,
    val model: ModelDefinition,
    val retryAtEpochMs: Long,
    val readerContext: ReaderPromptContext?
)

private enum class ClipboardTarget(val label: String) {
    STORY_BIBLE("Story Bible"), BOOK_TEXT("manuscript")
}

private val TARGET = 48.dp
private val ICON = 24.dp

@Composable
fun ChatScreen(
    context: android.content.Context,
    coordinator: ChatCoordinator,
    bookId: String,
    canonicalOffset: Int,
    models: List<ModelDefinition>,
    preferences: ChatPreferences,
    readerContext: ReaderPromptContext? = null,
    onCopyStoryBible: suspend (ClipboardScope) -> ClipboardCopyResult = {
        ClipboardCopyResult.Failed("Authenticated Story Bible unavailable")
    },
    onCopyBookText: suspend (ClipboardScope) -> ClipboardCopyResult = {
        ClipboardCopyResult.Failed("Book text unavailable")
    },
    onReturnToReader: () -> Unit = {}
) {
    var model by remember { mutableStateOf(models.firstOrNull { it.id == preferences.selectedModelId() } ?: models.first()) }
    var mode by remember { mutableStateOf(preferences.spoilerMode()) }
    val key = ConversationKey(bookId, model.id, mode)
    var turns by remember(key, canonicalOffset) { mutableStateOf<List<ChatTurnEntity>>(emptyList()) }
    var prompt by remember { mutableStateOf("") }
    var status by remember(key, canonicalOffset) { mutableStateOf("") }
    var failedAttempt by remember(key, canonicalOffset) { mutableStateOf<FailedChatAttempt?>(null) }
    var confirmingRetry by remember(key, canonicalOffset) { mutableStateOf(false) }
    var attempting by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    var clipboardScope by rememberSaveable { mutableStateOf(ClipboardScope.UP_TO_HERE) }
    var pendingEntireCopy by remember { mutableStateOf<ClipboardTarget?>(null) }
    var copying by remember { mutableStateOf(false) }
    var pendingReaderContext by remember(key, readerContext) { mutableStateOf(readerContext) }
    val scope = rememberCoroutineScope()
    val transcriptState = rememberLazyListState()
    val arbiter = remember { AskGestureArbiter() }
    val touchExploration = rememberTouchExplorationEnabled()

    fun copy(target: ClipboardTarget, copyScope: ClipboardScope) {
        if (copyScope == ClipboardScope.ENTIRE_DOCUMENT) {
            pendingEntireCopy = target
            return
        }
        copying = true
        scope.launch {
            val result = when (target) {
                ClipboardTarget.STORY_BIBLE -> onCopyStoryBible(copyScope)
                ClipboardTarget.BOOK_TEXT -> onCopyBookText(copyScope)
            }
            status = result.message(target)
            copying = false
        }
    }

    LaunchedEffect(bookId, model.id, mode, canonicalOffset) {
        turns = coordinator.transcript(key, canonicalOffset)
    }
    LaunchedEffect(turns.size) {
        if (turns.isNotEmpty()) transcriptState.animateScrollToItem(turns.lastIndex)
    }

    // The one submit path. Typed send, voice send, and any future entry point share it exactly,
    // so provider failure, retry capture, token receipt, reader context, and notifications match.
    fun submit(body: String) {
        val submitted = body.trim()
        if (submitted.isBlank() || attempting || confirmingRetry) return
        attempting = true
        prompt = submitted
        status = "Waiting for ${model.label}…"
        scope.launch {
            val attachedContext = pendingReaderContext
            runCatching { coordinator.ask(key, canonicalOffset, model, submitted, attachedContext) }
                .onSuccess {
                    turns = it.turns
                    prompt = ""
                    pendingReaderContext = null
                    failedAttempt = null
                    status = "${it.usage.inputTokens} in · ${it.usage.outputTokens} out · ${it.usage.label}"
                    ChatNotifications.show(context, it.turns.lastOrNull()?.normalizedText?.let(::NormalizedAnswer))
                }
                .onFailure { failure ->
                    val provider = failure as? ProviderPipelineException
                    failedAttempt = if (provider?.kind == com.storyglass.narration.providers.ProviderFailureKind.CONTEXT_TOO_LARGE) {
                        null
                    } else {
                        FailedChatAttempt(
                            submitted, key, model,
                            System.currentTimeMillis() + (provider?.notBeforeDelaySeconds ?: 0) * 1_000L,
                            attachedContext
                        )
                    }
                    prompt = submitted
                    status = provider?.userMessage ?: "Provider unavailable"
                }
            attempting = false
        }
    }

    val voice = rememberAskVoiceController(
        requestInFlight = attempting || confirmingRetry,
        onStatus = { status = it },
        onSubmit = { recognized ->
            submit(if (prompt.isBlank()) recognized else "${prompt.trimEnd()} ${recognized.trim()}")
        }
    )
    LaunchedEffect(voice.state, attempting) {
        if (voice.state == AskVoiceState.SUBMITTING && !attempting) voice.submitFinished()
    }

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            )
    ) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Ask StoryGlass",
                Modifier.weight(1f).testTag("ask-title"),
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold
                ),
                color = MaterialTheme.colorScheme.onBackground
            )
            IconButton(
                onClick = {
                    scope.launch {
                        coordinator.newChat(key, canonicalOffset)
                        turns = emptyList()
                        prompt = ""
                        failedAttempt = null
                        confirmingRetry = false
                        pendingReaderContext = readerContext
                        status = "Active chat cleared"
                    }
                },
                modifier = Modifier.size(TARGET).testTag("ask-new-chat"),
                enabled = !attempting
            ) {
                Icon(Icons.Filled.Add, "New chat", Modifier.size(ICON))
            }
        }

        Row(
            Modifier.fillMaxWidth().heightIn(min = TARGET).padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Up to here",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Switch(
                checked = clipboardScope == ClipboardScope.ENTIRE_DOCUMENT,
                onCheckedChange = {
                    clipboardScope = if (it) ClipboardScope.ENTIRE_DOCUMENT else ClipboardScope.UP_TO_HERE
                },
                modifier = Modifier.testTag("ask-copy-entire-scope")
                    .semantics { contentDescription = "Copy entire document" },
                enabled = !copying && !attempting
            )
            Text(
                "Entire",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = { copy(ClipboardTarget.BOOK_TEXT, clipboardScope) },
                modifier = Modifier.weight(1f).heightIn(min = TARGET).testTag("ask-copy-manuscript"),
                enabled = !copying && !attempting
            ) { Text("Copy manuscript", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
            TextButton(
                onClick = { copy(ClipboardTarget.STORY_BIBLE, clipboardScope) },
                modifier = Modifier.weight(1f).heightIn(min = TARGET).testTag("ask-copy-story-bible"),
                enabled = !copying && !attempting
            ) { Text("Copy Story Bible", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
        }

        Row(
            Modifier.fillMaxWidth().height(TARGET).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                TextButton(
                    onClick = { modelMenuOpen = true },
                    modifier = Modifier.heightIn(min = TARGET).testTag("ask-model-menu")
                        .semantics { contentDescription = "Model: ${model.label}" },
                    enabled = !attempting
                ) {
                    Text(
                        model.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                    Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(ICON), MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(expanded = modelMenuOpen, onDismissRequest = { modelMenuOpen = false }) {
                    models.forEach { candidate ->
                        val chosen = candidate.id == model.id
                        DropdownMenuItem(
                            text = { Text(candidate.label, style = MaterialTheme.typography.labelLarge) },
                            onClick = {
                                model = candidate
                                preferences.setModel(candidate.id)
                                modelMenuOpen = false
                            },
                            modifier = Modifier.semantics { selected = chosen },
                            trailingIcon = { if (chosen) Icon(Icons.Filled.Check, null, Modifier.size(ICON)) }
                        )
                    }
                }
            }
            // Grounding is exposed to assistive technology only; no chapter or excerpt is drawn.
            pendingReaderContext?.let { grounding ->
                Box(
                    Modifier.size(1.dp).clearAndSetSemantics {
                        contentDescription = "Question will be grounded at ${grounding.chapterLabel}"
                    }
                )
            }
            Text(
                "Spoilers",
                Modifier.clearAndSetSemantics { },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Switch(
                checked = mode == SpoilerMode.ON,
                onCheckedChange = { on ->
                    mode = if (on) SpoilerMode.ON else SpoilerMode.OFF
                    preferences.setMode(mode)
                },
                modifier = Modifier.testTag("ask-spoilers").semantics { contentDescription = "Spoilers" },
                enabled = !attempting
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.24f))

        Box(
            Modifier.weight(1f).fillMaxWidth().testTag("ask-transcript")
                .askDoubleTapReturn(arbiter, onReturnToReader)
                .askBackgroundTap(!touchExploration, arbiter) { voice.backgroundTap() }
                .semantics {
                    stateDescription = when (voice.state) {
                        AskVoiceState.LISTENING, AskVoiceState.STARTING -> "Listening"
                        AskVoiceState.READY -> "Ready to send"
                        AskVoiceState.FINALIZING -> "Finishing"
                        AskVoiceState.SUBMITTING -> "Sending"
                        else -> "Idle"
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(voice.micLabel()) { voice.micPressed(); true }
                    )
                }
        ) {
            Box(Modifier.matchParentSize().testTag("ask-transcript-background"))
            SelectionContainer {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = transcriptState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 16.dp, vertical = 12.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(turns, key = { it.turnRowId }) { turn -> TurnRow(turn) }
                }
            }
        }

        if (status.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    status,
                    Modifier.weight(1f).testTag("ask-status").semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (failedAttempt != null && !confirmingRetry) {
                    TextButton(onClick = { confirmingRetry = true }, enabled = !attempting) { Text("Retry") }
                }
            }
        } else if (failedAttempt != null && !confirmingRetry) {
            TextButton(
                onClick = { confirmingRetry = true },
                modifier = Modifier.padding(horizontal = 16.dp),
                enabled = !attempting
            ) { Text("Retry") }
        }

        if (confirmingRetry) {
            AlertDialog(
                onDismissRequest = { confirmingRetry = false },
                title = { Text("Retry") },
                text = { Text(RetryChargeWarning.TEXT) },
                confirmButton = {
                    TextButton(onClick = {
                        val failed = failedAttempt?.takeIf { it.key == key } ?: return@TextButton
                        val remaining = failed.retryAtEpochMs - System.currentTimeMillis()
                        if (remaining > 0) {
                            status = "Retry is not available yet"
                            return@TextButton
                        }
                        confirmingRetry = false
                        attempting = true
                        status = "Waiting for ${failed.model.label}…"
                        scope.launch {
                            runCatching { coordinator.resubmit(failed.key, canonicalOffset, failed.model, failed.prompt,
                                RetryChargeWarning.TEXT, failed.retryAtEpochMs, failed.readerContext) }
                                .onSuccess {
                                    turns = it.turns; failedAttempt = null; prompt = ""
                                    pendingReaderContext = null
                                    status = "${it.usage.inputTokens} in · ${it.usage.outputTokens} out · ${it.usage.label}"
                                    ChatNotifications.show(context, it.turns.lastOrNull()?.normalizedText?.let(::NormalizedAnswer))
                                }
                                .onFailure { failure ->
                                    val provider = failure as? ProviderPipelineException
                                    val retryAt = System.currentTimeMillis() + (provider?.notBeforeDelaySeconds ?: 0) * 1_000L
                                    failedAttempt = if (provider?.kind == com.storyglass.narration.providers.ProviderFailureKind.CONTEXT_TOO_LARGE) {
                                        null
                                    } else {
                                        failed.copy(retryAtEpochMs = retryAt)
                                    }
                                    prompt = failed.prompt
                                    status = provider?.userMessage ?: "Provider unavailable"
                                }
                            attempting = false
                        }
                    }) { Text("Confirm retry") }
                },
                dismissButton = { TextButton(onClick = { confirmingRetry = false }) { Text("Cancel") } }
            )
        }

        pendingEntireCopy?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingEntireCopy = null },
                title = { Text("Copy entire ${target.label}") },
                text = { Text("This includes material beyond your current reading position and may reveal spoilers.") },
                confirmButton = {
                    TextButton(onClick = {
                        pendingEntireCopy = null
                        copying = true
                        scope.launch {
                            val result = when (target) {
                                ClipboardTarget.STORY_BIBLE -> onCopyStoryBible(ClipboardScope.ENTIRE_DOCUMENT)
                                ClipboardTarget.BOOK_TEXT -> onCopyBookText(ClipboardScope.ENTIRE_DOCUMENT)
                            }
                            status = result.message(target)
                            copying = false
                        }
                    }, modifier = Modifier.testTag("ask-copy-entire-confirm")) { Text("Copy with spoilers") }
                },
                dismissButton = {
                    TextButton(
                        onClick = { pendingEntireCopy = null },
                        modifier = Modifier.testTag("ask-copy-entire-cancel")
                    ) { Text("Cancel") }
                }
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.24f))

        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(8.dp)
                .imePadding().navigationBarsPadding(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = prompt,
                onValueChange = { prompt = it },
                modifier = Modifier.weight(1f).testTag("ask-composer").onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && !event.isShiftPressed) {
                        submit(prompt)
                        true
                    } else false
                },
                placeholder = {
                    Text(
                        when {
                            voice.state == AskVoiceState.READY -> voice.model.finalText
                            voice.recognizing -> voice.partial.ifBlank { "Listening…" }
                            else -> "Ask a question"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit(prompt) }),
                maxLines = 4,
                shape = RoundedCornerShape(24.dp)
            )
            IconButton(
                onClick = { voice.micPressed() },
                modifier = Modifier.size(TARGET).testTag("ask-mic")
            ) {
                Icon(
                    imageVector = when {
                        voice.state == AskVoiceState.UNAVAILABLE || !voice.recognizerAvailable -> Icons.Filled.MicOff
                        voice.state == AskVoiceState.READY -> Icons.AutoMirrored.Filled.Send
                        voice.recognizing -> Icons.Filled.Stop
                        else -> Icons.Filled.Mic
                    },
                    contentDescription = voice.micLabel(),
                    modifier = Modifier.size(ICON),
                    tint = if (voice.recognizing) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = { submit(prompt) },
                modifier = Modifier.size(TARGET).testTag("ask-send"),
                enabled = prompt.isNotBlank() && !attempting && !confirmingRetry
            ) {
                if (attempting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp).testTag("ask-send-progress"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        "Send",
                        Modifier.size(ICON),
                        tint = if (prompt.isNotBlank() && !confirmingRetry)
                            MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun ClipboardCopyResult.message(target: ClipboardTarget): String = when (this) {
    is ClipboardCopyResult.Copied -> "Copied ${target.label} · $byteCount bytes"
    ClipboardCopyResult.Empty -> "Nothing to copy"
    is ClipboardCopyResult.TooLarge -> "${target.label} is too large for the clipboard · choose Up to here"
    is ClipboardCopyResult.Failed -> reason
}

@Composable
private fun TurnRow(turn: ChatTurnEntity) {
    val user = turn.role == "USER"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            if (user) "You" else "StoryGlass",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (user) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
        )
        Text(
            turn.normalizedText,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}

private fun AskVoiceController.micLabel(): String = when {
    state == AskVoiceState.UNAVAILABLE || !recognizerAvailable -> "Voice input unavailable"
    state == AskVoiceState.READY -> "Send dictated question"
    recognizing -> "Stop and send"
    else -> "Ask by voice"
}
