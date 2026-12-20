package com.storyglass.narration.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.storyglass.narration.createReaderComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.common.FlagSet
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderPlaybackStateTest {
    @get:Rule val compose = createReaderComposeRule()

    @Test fun externalPlaybackAndPauseImmediatelyChangeIconAndAction() {
        val source = Transport()
        compose.setContent {
            val playing by rememberNarrationPlaying(source.player)
            MaterialTheme { ReaderPlayPauseControl(playing) { source.change(!source.playing) } }
        }
        compose.onNodeWithContentDescription("Play").assertExists()
        compose.runOnIdle { source.change(true) } // Headset/background playback, no UI click.
        compose.onNodeWithContentDescription("Pause").assertExists().performClick()
        compose.onNodeWithContentDescription("Play").assertExists().performClick()
        compose.onNodeWithContentDescription("Pause").assertExists()
        compose.runOnIdle { source.change(false) }
        compose.onNodeWithContentDescription("Play").assertExists()
    }

    @Test fun reopeningReaderSamplesAlreadyPlayingControllerWithoutWaitingForPosition() {
        val source = Transport(true)
        compose.setContent {
            val playing by rememberNarrationPlaying(source.player)
            MaterialTheme { ReaderPlayPauseControl(playing) {} }
        }
        compose.onNodeWithContentDescription("Pause").assertExists()
    }

    @Test fun bufferingStopAndEndUseActualPlaybackRatherThanPlayIntent() {
        val source = Transport(true)
        compose.setContent {
            val playing by rememberNarrationPlaying(source.player)
            MaterialTheme { ReaderPlayPauseControl(playing) {} }
        }
        for (state in listOf(false, true, false, true, false)) {
            compose.runOnIdle { source.change(state, eventsOnly = true) }
            compose.onNodeWithContentDescription(if (state) "Pause" else "Play").assertExists()
        }
    }

    @Test fun replacingOrDisconnectingControllerRemovesOldListenerAndResamplesState() {
        val old = Transport(true)
        val replacement = Transport(false)
        var source by mutableStateOf<Player?>(old.player)
        compose.setContent {
            val playing by rememberNarrationPlaying(source)
            MaterialTheme { ReaderPlayPauseControl(playing) {} }
        }
        compose.onNodeWithContentDescription("Pause").assertExists()
        compose.runOnIdle { source = replacement.player }
        compose.onNodeWithContentDescription("Play").assertExists()
        compose.runOnIdle {
            assertEquals(0, old.listeners.size)
            old.change(true)
            replacement.change(true)
        }
        compose.onNodeWithContentDescription("Pause").assertExists()
        compose.runOnIdle { source = null }
        compose.onNodeWithContentDescription("Play").assertExists()
        compose.runOnIdle { assertEquals(0, replacement.listeners.size) }
    }

    @Test fun leavingReaderDetachesListener() {
        val source = Transport()
        var readerVisible by mutableStateOf(true)
        compose.setContent {
            if (readerVisible) {
                val playing by rememberNarrationPlaying(source.player)
                MaterialTheme { ReaderPlayPauseControl(playing) {} }
            }
        }
        compose.runOnIdle { assertEquals(1, source.listeners.size); readerVisible = false }
        compose.runOnIdle { assertEquals(0, source.listeners.size) }
    }

    private class Transport(var playing: Boolean = false) {
        val listeners = mutableListOf<Player.Listener>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) {
            proxy, method, args -> when (method.name) {
                "isPlaying" -> playing
                "addListener" -> { listeners.add(args!![0] as Player.Listener); null }
                "removeListener" -> { listeners.remove(args!![0] as Player.Listener); null }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "ReaderTestTransport"
                else -> error("Unexpected Player method: ${method.name}")
            }
        } as Player

        fun change(value: Boolean, eventsOnly: Boolean = false) {
            playing = value
            listeners.toList().forEach {
                if (eventsOnly) it.onEvents(player, Player.Events(FlagSet.Builder()
                    .add(Player.EVENT_IS_PLAYING_CHANGED).build()))
                else it.onIsPlayingChanged(value)
            }
        }
    }
}
