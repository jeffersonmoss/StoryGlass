package com.storyglass.narration.chat

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.storyglass.narration.MainActivity
import com.storyglass.narration.models.BuiltInModels
import com.storyglass.narration.persistence.BookEntity
import com.storyglass.narration.persistence.StoryGlassDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GeneratedAskClipboardScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, StoryGlassDatabase::class.java)
        .allowMainThreadQueries().build()

    @After fun close() = database.close()

    @Test fun visibleCopyButtonsShareSpoilerScopeAndEntireCopyRequiresConfirmation() {
        val bibleCalls = mutableListOf<ClipboardScope>()
        val bookCalls = mutableListOf<ClipboardScope>()
        val dao = database.storyGlassDao()
        runBlocking { dao.insertBook(BookEntity("clipboard-book", "Fixture", 30, 0, 1, "fixture")) }
        val coordinator = ChatCoordinator(ChatRepository(dao))
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    ChatScreen(
                        context = context,
                        coordinator = coordinator,
                        bookId = "clipboard-book",
                        canonicalOffset = 12,
                        models = listOf(BuiltInModels.OPENROUTER),
                        preferences = ChatPreferences(context),
                        onCopyStoryBible = {
                            bibleCalls += it
                            ClipboardCopyResult.Copied(42)
                        },
                        onCopyBookText = {
                            bookCalls += it
                            ClipboardCopyResult.Failed("Clipboard unavailable")
                        }
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("ask-copy-manuscript").assertExists()
        compose.onNodeWithTag("ask-copy-story-bible").assertExists()
        compose.onNodeWithTag("ask-copy-entire-scope").assertIsOff()

        compose.onNodeWithTag("ask-copy-manuscript").performClick()
        compose.waitUntil(5_000) { bookCalls.size == 1 }
        assertEquals(listOf(ClipboardScope.UP_TO_HERE), bookCalls)
        compose.onNodeWithTag("ask-status").assertTextContains("Clipboard unavailable", substring = true)

        compose.onNodeWithTag("ask-copy-entire-scope").performClick()
        compose.onNodeWithTag("ask-copy-entire-scope").assertIsOn()
        compose.onNodeWithTag("ask-copy-story-bible").performClick()
        compose.onNodeWithText("This includes material beyond your current reading position and may reveal spoilers.")
            .assertExists()
        compose.onNodeWithTag("ask-copy-entire-cancel").performClick()
        assertEquals(emptyList<ClipboardScope>(), bibleCalls)

        compose.onNodeWithTag("ask-copy-story-bible").performClick()
        compose.onNodeWithTag("ask-copy-entire-confirm").performClick()
        compose.waitUntil(5_000) { bibleCalls.size == 1 }
        assertEquals(listOf(ClipboardScope.ENTIRE_DOCUMENT), bibleCalls)
        compose.onNodeWithTag("ask-status").assertTextContains("Copied Story Bible", substring = true)
    }
}
