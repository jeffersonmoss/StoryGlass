package com.storyglass.narration.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** API 33+ System UI reads lock-screen text from MediaSession metadata. */
@OptIn(UnstableApi::class)
object LockScreenNarrationMetadata {
    fun updateCurrent(player: Player, excerpt: String) {
        val index = player.currentMediaItemIndex
        if (index !in 0 until player.mediaItemCount) return
        val current = player.getMediaItemAt(index)
        player.replaceMediaItem(
            index,
            current.buildUpon().setMediaMetadata(withExcerpt(current.mediaMetadata, excerpt)).build()
        )
    }

    fun clearCurrent(player: Player) {
        val index = player.currentMediaItemIndex
        if (index !in 0 until player.mediaItemCount) return
        val current = player.getMediaItemAt(index)
        player.replaceMediaItem(
            index,
            current.buildUpon().setMediaMetadata(withoutExcerpt(current.mediaMetadata)).build()
        )
    }

    internal fun withExcerpt(current: MediaMetadata, excerpt: String): MediaMetadata {
        val lines = LockScreenNarrationExcerpt.mediaLines(excerpt)
        return current.buildUpon()
            .setTitle(lines.title)
            .setDisplayTitle(lines.title)
            .setArtist(lines.artist)
            .setAlbumTitle("StoryGlass · Just read")
            .setSubtitle(excerpt)
            .setDescription(excerpt)
            .build()
    }

    internal fun withoutExcerpt(current: MediaMetadata): MediaMetadata = current.buildUpon()
        .setTitle("StoryGlass")
        .setDisplayTitle("StoryGlass")
        .setArtist(null)
        .setAlbumTitle(null)
        .setSubtitle(null)
        .setDescription(null)
        .build()
}
