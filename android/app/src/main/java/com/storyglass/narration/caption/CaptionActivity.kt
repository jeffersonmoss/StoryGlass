package com.storyglass.narration.caption

import android.os.Bundle
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storyglass.narration.playback.ServiceCaptionSnapshot
import com.storyglass.narration.playback.ServiceCaptionState
import com.storyglass.narration.ui.theme.StoryGlassTheme
import com.storyglass.narration.ui.theme.ThemeModeStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * This is opened only by an explicit in-app tap. It may be shown over a locked
 * device but never dismisses the keyguard or turns the screen on. Android has
 * no stable third-party API for a full-size Pixel/OEM lock-screen caption host.
 */
class CaptionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        setContent {
            StoryGlassTheme(ThemeModeStore(applicationContext).read()) {
                CaptionScreen()
            }
        }
    }
}

@Composable private fun CaptionScreen() {
    val snapshot by ServiceCaptionState.snapshots.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { ServiceCaptionState.requestRefresh() }
    val context = LocalContext.current
    val sizeStore = remember(context) { CaptionTextSizeStore(context) }
    var textSizeSp by remember { mutableIntStateOf(sizeStore.load()) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    snapshot?.bookTitle.orEmpty(),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { textSizeSp = sizeStore.step(textSizeSp, -1) },
                    enabled = textSizeSp > CaptionTextSizeStore.MIN_SP,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = "Smaller caption text" },
                    contentPadding = PaddingValues(0.dp)
                ) { Text("A−") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { textSizeSp = sizeStore.step(textSizeSp, 1) },
                    enabled = textSizeSp < CaptionTextSizeStore.MAX_SP,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = "Larger caption text" },
                    contentPadding = PaddingValues(0.dp)
                ) { Text("A+") }
            }
            CaptionContent(snapshot, textSizeSp, Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable private fun CaptionContent(snapshot: ServiceCaptionSnapshot?, textSizeSp: Int, modifier: Modifier) {
    if (snapshot == null || snapshot.displayText.isBlank()) {
        Text(
            "Start narration, then open captions from the media notification or Settings.",
            modifier = modifier.fillMaxSize().padding(bottom = 12.dp),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val frame = CaptionDisplayFrame(
        bookTitle = snapshot.bookTitle,
        displayText = snapshot.displayText,
        currentWordStart = snapshot.currentWordStart,
        currentWordEnd = snapshot.currentWordEnd,
        revision = snapshot.revision
    )
    val wordStart = frame.currentWordStart.coerceIn(0, frame.displayText.length)
    val wordEnd = frame.currentWordEnd.coerceIn(wordStart, frame.displayText.length)
    val preceding = frame.displayText.substring(0, wordStart)
    val currentWord = frame.displayText.substring(wordStart, wordEnd)
    val contextScroll = rememberScrollState()
    LaunchedEffect(frame.revision, textSizeSp) { contextScroll.scrollTo(contextScroll.maxValue) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (preceding.isNotBlank()) Column(
                Modifier.fillMaxSize().verticalScroll(contextScroll),
                verticalArrangement = Arrangement.Bottom
            ) {
                Text(
                    preceding,
                    modifier = Modifier.fillMaxWidth(),
                    fontSize = textSizeSp.sp,
                    lineHeight = (textSizeSp * 1.16f).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Start
                )
            }
        }
        if (snapshot.hasCurrentWord) Text(
            currentWord,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                .semantics { contentDescription = "Current spoken word" },
            fontSize = textSizeSp.sp,
            lineHeight = (textSizeSp * 1.16f).sp,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Start
        )
    }
}
