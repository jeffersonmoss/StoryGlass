package com.storyglass.narration.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider

@OptIn(UnstableApi::class)
class StoryGlassMediaNotificationProvider(
    context: Context,
    private val recentExcerpt: () -> String
) : DefaultMediaNotificationProvider(context) {
    override fun getNotificationContentTitle(mediaMetadata: MediaMetadata): CharSequence {
        val excerpt = recentExcerpt()
        return if (excerpt.isBlank()) "StoryGlass"
        else LockScreenNarrationExcerpt.mediaLines(excerpt).title
    }

    override fun getNotificationContentText(mediaMetadata: MediaMetadata): CharSequence {
        val excerpt = recentExcerpt()
        return if (excerpt.isBlank()) ""
        else LockScreenNarrationExcerpt.mediaLines(excerpt).artist
    }
}
