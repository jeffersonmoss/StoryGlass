package com.storyglass.narration.playback

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.IdentityHashMap

/** The service is the only owner allowed to translate external media commands into effects. */
interface PocketMediaCommandOwner {
    fun requestPlay()
    fun requestPause()
    fun requestStop()
    fun requestRewind()
    fun requestAskToggle()
    fun requestForward()
    fun requestDirectSeek(mediaItemIndex: Int?, positionMs: Long)
    fun requestPlaybackParameters(parameters: PlaybackParameters)
}

/**
 * Normalizes Media3, System UI, and headset commands before they reach ExoPlayer.
 *
 * Handling commands in the Player avoids the old "perform a seek, then return unsupported" path:
 * MediaSession sees an ordinary successful Player call, while the owner performs exactly one effect.
 */
@OptIn(UnstableApi::class)
class PocketCommandPlayer(
    delegate: Player,
    private val owner: PocketMediaCommandOwner
) : ForwardingPlayer(delegate) {
    private val listeners = IdentityHashMap<Player.Listener, ForwardingPlayerListener>()

    override fun isCommandAvailable(command: Int): Boolean =
        command in SEMANTIC_COMMANDS || super.isCommandAvailable(command)

    override fun getAvailableCommands(): Player.Commands = withSemanticCommands(super.getAvailableCommands())

    @Synchronized override fun addListener(listener: Player.Listener) {
        if (listeners.containsKey(listener)) return
        val forwarding = object : ForwardingPlayerListener(listener) {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                listener.onAvailableCommandsChanged(withSemanticCommands(availableCommands))
            }
        }
        listeners[listener] = forwarding
        super.addListener(forwarding)
    }

    @Synchronized override fun removeListener(listener: Player.Listener) {
        val forwarding = listeners.remove(listener) ?: return
        super.removeListener(forwarding)
    }

    override fun play() = owner.requestPlay()
    override fun pause() = owner.requestPause()
    override fun setPlayWhenReady(playWhenReady: Boolean) =
        if (playWhenReady) owner.requestPlay() else owner.requestPause()

    override fun stop() = owner.requestStop()
    override fun seekToDefaultPosition() = owner.requestDirectSeek(null, androidx.media3.common.C.TIME_UNSET)
    override fun seekToDefaultPosition(mediaItemIndex: Int) =
        owner.requestDirectSeek(mediaItemIndex, androidx.media3.common.C.TIME_UNSET)
    override fun seekTo(positionMs: Long) = owner.requestDirectSeek(null, positionMs)
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) =
        owner.requestDirectSeek(mediaItemIndex, positionMs)
    override fun seekBack() = owner.requestRewind()
    override fun seekToPrevious() = owner.requestRewind()
    override fun seekToPreviousMediaItem() = owner.requestRewind()
    @Suppress("DEPRECATION")
    override fun seekToPreviousWindow() = owner.requestRewind()

    override fun seekForward() = owner.requestForward()
    override fun seekToNext() = owner.requestForward()
    override fun seekToNextMediaItem() = owner.requestForward()
    @Suppress("DEPRECATION")
    override fun seekToNextWindow() = owner.requestForward()
    @Suppress("DEPRECATION")
    override fun next() = owner.requestForward()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) =
        owner.requestPlaybackParameters(playbackParameters)
    override fun setPlaybackSpeed(speed: Float) =
        owner.requestPlaybackParameters(PlaybackParameters(speed))

    private fun withSemanticCommands(commands: Player.Commands): Player.Commands = commands.buildUpon()
        .add(Player.COMMAND_SEEK_BACK)
        .add(Player.COMMAND_SEEK_FORWARD)
        .add(Player.COMMAND_SEEK_TO_PREVIOUS)
        .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        .add(Player.COMMAND_SEEK_TO_NEXT)
        .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        .build()

    private companion object {
        val SEMANTIC_COMMANDS = setOf(
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
        )
    }
}
