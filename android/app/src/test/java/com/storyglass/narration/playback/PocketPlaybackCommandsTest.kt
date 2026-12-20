package com.storyglass.narration.playback

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PocketPlaybackCommandsTest {
    @Test fun forwardingAdapterDeclaresEveryListenerCallback() {
        val callbacks = Player.Listener::class.java.methods
            .filter { it.declaringClass == Player.Listener::class.java && !Modifier.isStatic(it.modifiers) }
            .map { it.name to it.parameterTypes.toList() }
            .toSet()
        val forwarded = ForwardingPlayerListener::class.java.declaredMethods
            .map { it.name to it.parameterTypes.toList() }
            .toSet()

        assertTrue(callbacks.all(forwarded::contains))
    }

    @Suppress("DEPRECATION")
    @Test fun everyMediaAliasUsesTheOwnersDirectionalSkipAction() {
        val delegate = fakePlayer(Player.Commands.EMPTY)
        val owner = RecordingOwner()
        val player = PocketCommandPlayer(delegate, owner)

        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertTrue(player.availableCommands.contains(Player.COMMAND_SEEK_BACK))
        assertTrue(player.availableCommands.contains(Player.COMMAND_SEEK_FORWARD))

        player.play()
        player.pause()
        player.seekBack()
        player.seekToPrevious()
        player.seekToPreviousMediaItem()
        player.seekToPreviousWindow()
        player.seekForward()
        player.seekToNext()
        player.seekToNextMediaItem()
        player.seekToNextWindow()
        player.next()
        assertEquals(1, owner.plays)
        assertEquals(1, owner.pauses)
        assertEquals(4, owner.rewinds)
        assertEquals(5, owner.forwards)
        assertEquals(0, owner.asks)
    }

    private fun fakePlayer(commands: Player.Commands): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java)
    ) { _, method, args ->
        when (method.name) {
            "getAvailableCommands" -> commands
            "isCommandAvailable" -> commands.contains(args!![0] as Int)
            "hashCode" -> System.identityHashCode(this)
            "equals" -> false
            "toString" -> "FakeSingleItemPlayer"
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        }
    } as Player

    private class RecordingOwner : PocketMediaCommandOwner {
        var plays = 0
        var pauses = 0
        var rewinds = 0
        var asks = 0
        var forwards = 0
        override fun requestPlay() { plays++ }
        override fun requestPause() { pauses++ }
        override fun requestStop() = Unit
        override fun requestRewind() { rewinds++ }
        override fun requestAskToggle() { asks++ }
        override fun requestForward() { forwards++ }
        override fun requestDirectSeek(mediaItemIndex: Int?, positionMs: Long) = Unit
        override fun requestPlaybackParameters(parameters: PlaybackParameters) = Unit
    }
}
