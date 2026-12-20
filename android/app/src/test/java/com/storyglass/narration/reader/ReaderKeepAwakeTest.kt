package com.storyglass.narration.reader

import android.content.Context
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import com.storyglass.narration.createReaderComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderKeepAwakeTest {
    @get:Rule val compose = createReaderComposeRule()
    private var enabled by mutableStateOf(true)
    private var playing by mutableStateOf(true)
    private var focused by mutableStateOf(true)
    private var showReader by mutableStateOf(true)
    private val follow = ReaderFollowController()
    private lateinit var readerView: View
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val windowInfo = object : WindowInfo {
        override val isWindowFocused: Boolean get() = focused
    }

    private fun mount(initialViewKeepAwake: Boolean = false) {
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        val context = ApplicationProvider.getApplicationContext<Context>()
        readerView = View(context).apply { keepScreenOn = initialViewKeepAwake }
        compose.setContent {
            CompositionLocalProvider(LocalView provides readerView, LocalLifecycleOwner provides owner,
                LocalWindowInfo provides windowInfo) {
                MaterialTheme { if (showReader) ReaderKeepAwake(enabled, playing, !follow.suspended) }
            }
        }
    }

    @Test fun pauseRestoresNormalTimeoutAndResumeReappliesWithoutChangingPreference() {
        mount()
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); playing = false }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn); assertTrue(enabled); playing = true }
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); enabled = false }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn) }
    }

    @Test fun losingWindowFocusOrBackgroundingReleasesAndReturningRestores() {
        mount()
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); focused = false }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn); focused = true }
        compose.runOnIdle {
            assertTrue(readerView.keepScreenOn)
            owner.registry.currentState = Lifecycle.State.STARTED
        }
        compose.runOnIdle {
            assertFalse(readerView.keepScreenOn)
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle { assertTrue(readerView.keepScreenOn) }
    }

    @Test fun leavingReaderReleasesAndReopeningRestoresButNotWhilePaused() {
        mount()
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); showReader = false }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn); showReader = true }
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); showReader = false; playing = false }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn); showReader = true }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn) }
    }

    @Test fun browsingAwayReleasesEvenWhileAudioPlaysAndReturningToLiveReapplies() {
        mount()
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); follow.onUserScroll(playing = true) }
        compose.runOnIdle {
            assertTrue(playing)
            assertTrue(enabled)
            assertFalse(readerView.keepScreenOn)
            follow.recenter()
        }
        compose.runOnIdle { assertTrue(readerView.keepScreenOn); playing = false; follow.onUserScroll(false) }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn); follow.recenter() }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn) }
    }

    @Test fun pausedOrDisabledReaderNeverAcquiresLease() {
        playing = false
        mount()
        compose.runOnIdle { assertFalse(readerView.keepScreenOn); enabled = false; playing = true }
        compose.runOnIdle { assertFalse(readerView.keepScreenOn) }
    }

    @Test fun disposingDoesNotClearAnUnrelatedPreexistingViewRequest() {
        mount(initialViewKeepAwake = true)
        compose.runOnIdle { showReader = false }
        compose.runOnIdle { assertTrue(readerView.keepScreenOn) }
    }

    @Test fun preferenceDefaultsOffAndPersistsAcrossFreshStoreInstances() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("reader_presentation", Context.MODE_PRIVATE)
        preferences.edit().remove(ReaderKeepAwakeStore.KEY).commit()
        try {
            assertFalse(ReaderKeepAwakeStore(context).load())
            ReaderKeepAwakeStore(context).save(true)
            assertTrue(ReaderKeepAwakeStore(context).load())
            ReaderKeepAwakeStore(context).save(false)
            assertFalse(ReaderKeepAwakeStore(context).load())
        } finally { preferences.edit().remove(ReaderKeepAwakeStore.KEY).commit() }
    }
}
