package com.storyglass.narration.reader

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.graphics.toArgb
import com.storyglass.narration.ui.theme.StoryGlassDarkColors
import com.storyglass.narration.ui.theme.StoryGlassLightColors

@RunWith(AndroidJUnit4::class)
class GeneratedReaderViewportTest {
    @Test fun generatedCanonicalReaderContractsHoldOnDevice() {
        val generated = (0 until 300).joinToString("\n\n") { "Generated paragraph $it." }
        val paragraphs = CanonicalParagraphs.from(generated)
        assertEquals(300, paragraphs.size)
        assertEquals(299, CanonicalParagraphs.indexFor(paragraphs, generated.length))
        val follow = ReaderFollowController()
        repeat(2_000) { assertEquals(FollowAction.None, follow.onNarrationEvent(it, .75f, true, true)) }
        follow.onUserScroll(true)
        assertEquals(FollowAction.None, follow.onNarrationEvent(20, .9f, true, true))
        follow.recenter()
        assertTrue(follow.onNarrationEvent(20, .9f, true, true) is FollowAction.ScrollToCanonical)
        val store = ReaderTextScaleStore(ApplicationProvider.getApplicationContext())
        assertEquals(115, store.pinchOnRelease(100, 1.25f, 2, false))
        assertEquals(115, store.pinchOnRelease(115, 2f, 2, true))
        assertTrue(StoryGlassDarkColors.primaryContainer.toArgb() != StoryGlassLightColors.primaryContainer.toArgb())
    }
}
