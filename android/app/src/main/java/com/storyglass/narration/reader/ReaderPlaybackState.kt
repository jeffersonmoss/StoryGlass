package com.storyglass.narration.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.media3.common.Player
import com.storyglass.narration.R

/** Transport state comes from the live player, never an asynchronous position snapshot. */
@Composable
internal fun rememberNarrationPlaying(player: Player?): State<Boolean> {
    val playing = remember(player) { mutableStateOf(player?.isPlaying == true) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing.value = player?.isPlaying == true
            }

            override fun onEvents(player: Player, events: Player.Events) {
                playing.value = player.isPlaying
            }
        }
        player?.addListener(listener)
        playing.value = player?.isPlaying == true
        onDispose { player?.removeListener(listener) }
    }
    return playing
}

@Composable
internal fun ReaderPlayPauseControl(playing: Boolean, onClick: () -> Unit) {
    ReaderAction(
        if (playing) R.drawable.ic_reader_pause else R.drawable.ic_reader_play,
        if (playing) "Pause" else "Play",
        androidx.compose.material3.MaterialTheme.colorScheme.primary,
        onClick
    )
}
