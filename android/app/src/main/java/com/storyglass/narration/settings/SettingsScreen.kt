package com.storyglass.narration.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.storyglass.narration.models.ModelRegistry
import com.storyglass.narration.chat.ChatNotifications
import com.storyglass.narration.chat.ChatPreferences
import com.storyglass.narration.providers.CapabilityState
import com.storyglass.narration.providers.GeminiClient
import com.storyglass.narration.providers.DeepSeekClient
import com.storyglass.narration.providers.OpenRouterClient
import com.storyglass.narration.providers.Provider
import com.storyglass.narration.providers.UrlConnectionTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.storyglass.narration.diagnostics.RuntimeDiagnostics
import com.storyglass.narration.caption.CaptionActivity
import com.storyglass.narration.reader.ReaderHistoryPresentation
import com.storyglass.narration.reader.ReaderSessionHistory

@Composable
fun SettingsScreen(
    context: Context,
    requestNotificationPermission: () -> Unit = {},
    canonicalLength: Int = 0,
    sessions: List<ReaderSessionHistory> = emptyList(),
    onSessionStart: (Int) -> Unit = {},
    onSessionLatest: (Int) -> Unit = {}
) {
    val credentials = remember { CredentialStore(context) }
    val registry = remember { ModelRegistry(context) }
    val transport = remember { UrlConnectionTransport() }
    val scope = rememberCoroutineScope()
    var openRouterEntry by remember { mutableStateOf("") }
    var geminiEntry by remember { mutableStateOf("") }
    var deepSeekEntry by remember { mutableStateOf("") }
    var openRouterMeta by remember { mutableStateOf(credentials.metadata(Provider.OPENROUTER)) }
    var geminiMeta by remember { mutableStateOf(credentials.metadata(Provider.GEMINI)) }
    var deepSeekMeta by remember { mutableStateOf(credentials.metadata(Provider.DEEPSEEK)) }
    var quota by remember { mutableStateOf<CapabilityState?>(null) }
    var deepSeekBalance by remember { mutableStateOf<CapabilityState?>(null) }
    var discovered by remember { mutableStateOf<List<String>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var customLabel by remember { mutableStateOf("") }
    var customId by remember { mutableStateOf("") }
    var customProvider by remember { mutableStateOf(Provider.OPENROUTER) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf(registry.all()) }
    val chatPreferences = remember { ChatPreferences(context) }
    var lockScreen by remember { mutableStateOf(chatPreferences.lockScreen()) }
    var diagnosticsEnabled by remember { mutableStateOf(chatPreferences.runtimeDiagnosticsEnabled()) }
    val runtimeDiagnostics = remember { RuntimeDiagnostics(context, chatPreferences) }
    val lockAskConsentStore = remember { LockScreenAskConsentStore(context) }
    var lockAskConsent by remember { mutableStateOf(lockAskConsentStore.accepted()) }
    var showSessions by remember { mutableStateOf(false) }
    val sessionRows = ReaderHistoryPresentation.sessionRows(sessions, canonicalLength = canonicalLength)
    suspend fun refreshBalance(provider: Provider, read: (CharArray) -> CapabilityState): CapabilityState =
        withContext(Dispatchers.IO) {
            runCatching { credentials.withCredential(provider, read) }.getOrElse {
                CapabilityState.Unavailable(provider, "Key unavailable", java.time.Instant.now())
            }
        }
    LaunchedEffect(openRouterMeta) {
        if (openRouterMeta != null) {
            quota = CapabilityState.Loading(Provider.OPENROUTER, java.time.Instant.now())
            quota = refreshBalance(Provider.OPENROUTER, OpenRouterClient(transport)::balanceOrQuota)
        }
    }
    LaunchedEffect(deepSeekMeta) {
        if (deepSeekMeta != null) {
            deepSeekBalance = CapabilityState.Loading(Provider.DEEPSEEK, java.time.Instant.now())
            deepSeekBalance = refreshBalance(Provider.DEEPSEEK, DeepSeekClient(transport)::balance)
        }
    }
    fun save(provider: Provider, entered: String) {
        val chars = entered.toCharArray()
        try {
            val metadata = credentials.save(provider, chars)
            when (provider) {
                Provider.OPENROUTER -> { openRouterMeta = metadata; openRouterEntry = "" }
                Provider.GEMINI -> { geminiMeta = metadata; geminiEntry = "" }
                Provider.DEEPSEEK -> { deepSeekMeta = metadata; deepSeekEntry = "" }
            }
            message = "Key saved"
        } catch (_: IllegalArgumentException) { message = "Keys must contain at least 12 characters" }
        finally { chars.fill('\u0000') }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Provider keys")
        Text("Reading and local playback need no key. Ask sends your question, recent conversation and reading context to the selected provider. Without a Story Bible, this can include all text through your position. Provider charges may apply.")
        CredentialEditor("OpenRouter ordinary key", openRouterEntry, { openRouterEntry = it }, openRouterMeta?.maskedId,
            { save(Provider.OPENROUTER, openRouterEntry) }, { credentials.delete(Provider.OPENROUTER); openRouterMeta = null; quota = null })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                quota = CapabilityState.Loading(Provider.OPENROUTER, java.time.Instant.now())
                scope.launch { quota = refreshBalance(Provider.OPENROUTER, OpenRouterClient(transport)::balanceOrQuota) }
            }, enabled = openRouterMeta != null && quota !is CapabilityState.Loading) { Text("Refresh OpenRouter balance") }
            Text(quotaText(quota), modifier = Modifier.padding(top = 12.dp))
        }
        CredentialEditor("Gemini key", geminiEntry, { geminiEntry = it }, geminiMeta?.maskedId,
            { save(Provider.GEMINI, geminiEntry) }, { credentials.delete(Provider.GEMINI); geminiMeta = null; discovered = emptyList() })
        Text("Monetary balance: Unsupported")
        Button(onClick = {
            scope.launch { val result = withContext(Dispatchers.IO) { credentials.withCredential(Provider.GEMINI) { GeminiClient(transport).discoverModels(it) } }
                result.onSuccess { discovered = it }.onFailure { message = "Model discovery unavailable" } }
        }, enabled = geminiMeta != null) { Text("Discover Gemini models") }
        if (discovered.isNotEmpty()) Text("Available: ${discovered.joinToString()}")
        CredentialEditor("DeepSeek direct key", deepSeekEntry, { deepSeekEntry = it }, deepSeekMeta?.maskedId,
            { save(Provider.DEEPSEEK, deepSeekEntry) }, {
                credentials.delete(Provider.DEEPSEEK); deepSeekMeta = null; deepSeekBalance = null
            })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                deepSeekBalance = CapabilityState.Loading(Provider.DEEPSEEK, java.time.Instant.now())
                scope.launch { deepSeekBalance = refreshBalance(Provider.DEEPSEEK, DeepSeekClient(transport)::balance) }
            }, enabled = deepSeekMeta != null && deepSeekBalance !is CapabilityState.Loading) { Text("Refresh DeepSeek balance") }
            Text(quotaText(deepSeekBalance), modifier = Modifier.padding(top = 12.dp))
        }

        Text("Models")
        models.forEach { model -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${model.label} · ${model.provider.name.lowercase()}\n${model.publicId}")
            if (!model.builtIn) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { editingId = model.id; customLabel = model.label; customId = model.publicId; customProvider = model.provider }) { Text("Edit") }
                Button(onClick = { registry.delete(model.id); models = registry.all(); if (editingId == model.id) editingId = null }) { Text("Delete") }
            }
        } }
        OutlinedTextField(customLabel, { customLabel = it }, label = { Text("Custom label") })
        OutlinedTextField(customId, { customId = it }, label = { Text("Public model ID") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Provider.OPENROUTER, Provider.GEMINI).forEach { provider -> Button(onClick = { customProvider = provider }, enabled = editingId == null && customProvider != provider) { Text(provider.name.lowercase()) } }
        }
        Button(onClick = { runCatching {
            editingId?.let { registry.update(it, customLabel, customId) } ?: registry.create(customLabel, customId, customProvider)
        }.onSuccess { models = registry.all(); customLabel = ""; customId = ""; editingId = null }.onFailure { message = "Label and model ID are required" } }) { Text(if (editingId == null) "Add custom model" else "Save custom model") }
        Text("To change a custom model's provider, delete the model and recreate it.")
        Text("Captions")
        Text("Open captions explicitly from the unlocked app. Pocket Ask voice input starts from the Ask control there; StoryGlass does not upload microphone audio.")
        Button(onClick = {
            context.startActivity(Intent(context, CaptionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }) { Text("Open large caption") }
        Text("The caption opens only when you tap this button. Android and OEM lock screens do not provide a dependable third-party full-size caption host, so StoryGlass does not create an automatic lock-screen surface.")

        Text("Current book sessions")
        if (sessionRows.isEmpty()) Text("No reading sessions for the current book yet.")
        else Button(onClick = { showSessions = true }) { Text("View ${sessionRows.size} sessions") }

        Text("Lock-screen questions and answers")
        Text(LockScreenAskConsentStore.DISCLOSURE)
        Text("Pocket Ask permission: ${if (lockAskConsent) "on" else "off"}")
        Button(onClick = { scope.launch {
            val selected = !lockAskConsent
            if (withContext(Dispatchers.IO) { lockAskConsentStore.write(selected) }) lockAskConsent = selected
            else message = "Lock-screen consent could not be saved"
        } }) { Text(if (lockAskConsent) "Turn durable Ask consent off" else "Turn durable Ask consent on") }
        Text("These independent options default off. Android and device policy control lock-screen visibility and authentication; StoryGlass adds no authentication.")
        Button(onClick = {
            val enabled = !lockScreen.textEnabled
            chatPreferences.setText(enabled)
            if (enabled) requestNotificationPermission() else ChatNotifications.cancel(context)
            lockScreen = chatPreferences.lockScreen()
        }) { Text("Lock-screen text: ${if (lockScreen.textEnabled) "on" else "off"}") }
        Button(onClick = {
            val enabled = !lockScreen.answerPreviewEnabled
            chatPreferences.setPreview(enabled)
            if (enabled) requestNotificationPermission() else ChatNotifications.cancel(context)
            lockScreen = chatPreferences.lockScreen()
        }) { Text("Answer preview: ${if (lockScreen.answerPreviewEnabled) "on" else "off"}") }
        Text("Answer previews contain at most 240 normalized Unicode code points. Full answers stay in the app.")
        Text("Private runtime diagnostics")
        Text("Content-free bounded diagnostics stay in private no-backup storage and default off. They are never exported or shown in logs.")
        Button(onClick = {
            diagnosticsEnabled = !diagnosticsEnabled
            chatPreferences.setRuntimeDiagnostics(diagnosticsEnabled)
        }) { Text("Runtime diagnostics: ${if (diagnosticsEnabled) "on" else "off"}") }
        Button(onClick = { runtimeDiagnostics.clear(); message = "Runtime diagnostics cleared" }) { Text("Clear runtime diagnostics") }
        Text("Narration voices")
        Text("Choose and preview installed embedded voices from Reader actions. Network-required voices are excluded. Gemini expressive narration is disabled in production; it cannot read credentials or send book text in this build.")
        if (message.isNotBlank()) Text(message)
    }
    if (showSessions) SessionHistoryDialog(
        rows = sessionRows,
        onDismiss = { showSessions = false },
        onStart = onSessionStart,
        onLatest = onSessionLatest
    )
}

@Composable private fun SessionHistoryDialog(
    rows: List<com.storyglass.narration.reader.ReaderSessionHistoryRow>,
    onDismiss: () -> Unit,
    onStart: (Int) -> Unit,
    onLatest: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reading sessions") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows, key = { it.stableId }) { row ->
                    Column {
                        Text("${row.headline} · ${row.status}")
                        Text("Started ${row.startedAt}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onStart(row.startCanonicalOffset); onDismiss() }) {
                                Text("Start ${row.startPercentage}%")
                            }
                            Button(
                                onClick = { row.endCanonicalOffset?.let { onLatest(it); onDismiss() } },
                                enabled = row.endAvailable
                            ) {
                                Text(row.endPercentage?.let { "End $it%" } ?: "End unknown")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun CredentialEditor(label: String, value: String, change: (String) -> Unit, masked: String?, save: () -> Unit, delete: () -> Unit) {
    Text(masked?.let { "$label saved as $it" } ?: "$label not saved")
    OutlinedTextField(value, change, Modifier.clearAndSetSemantics { contentDescription = "$label secure entry" }, label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(save, enabled = value.length >= CredentialMask.MIN_LENGTH) { Text("Save") }
        Button(delete, enabled = masked != null) { Text("Delete") }
    }
}

private fun quotaText(state: CapabilityState?): String = when (state) {
    null -> "Not refreshed"
    is CapabilityState.Loading -> "Loading"
    is CapabilityState.Balance -> state.amounts.entries.joinToString(" · ") { (currency, amount) -> "${amount.toPlainString()} $currency" }
    is CapabilityState.UsableQuota -> "Key limit remaining ${state.providerReportedAmount.toPlainString()} USD"
    is CapabilityState.NoFiniteQuotaReported -> "Account balance unavailable. No key limit reported."
    is CapabilityState.Unsupported -> "Unsupported"
    is CapabilityState.Unavailable -> state.reason
    is CapabilityState.Error -> state.reason
    is CapabilityState.Stale -> "Stale"
}
