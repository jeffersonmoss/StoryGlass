package com.storyglass.narration.playback

import androidx.media3.common.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LockScreenNarrationMetadataTest {
    @Test fun clearingMetadataRemovesEveryExcerptField() {
        val excerpt = "PRIVATE PRIOR BOOK EXCERPT"
        val withExcerpt = LockScreenNarrationMetadata.withExcerpt(
            MediaMetadata.Builder().setTitle("Book title").build(),
            excerpt
        )

        val cleared = LockScreenNarrationMetadata.withoutExcerpt(withExcerpt)

        assertEquals("StoryGlass", cleared.title)
        assertEquals("StoryGlass", cleared.displayTitle)
        assertNull(cleared.artist)
        assertNull(cleared.albumTitle)
        assertNull(cleared.subtitle)
        assertNull(cleared.description)
        assertFalse(cleared.toString().contains(excerpt))
    }
}
