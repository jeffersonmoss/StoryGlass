package com.storyglass.narration.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import com.storyglass.narration.createReaderComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.storyglass.narration.core.AuthorNames
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryInteractionTest {
    @get:Rule val compose = createReaderComposeRule()
    private fun book(i: Int, author: String = "Writer $i") = LibraryBook(
        "book-$i", "Book ${i.toString().padStart(2, '0')}", author, 0, 1_000, (100-i).toLong(), "edition-$i",
        true, LibraryContract.BIBLE_READY)

    @Test fun singleSelectDoubleOpenLongPressReviewAndOverflowAreIndependent() {
        val b = book(1)
        var opened = 0; var reviewed = 0; var exported = 0
        compose.setContent { MaterialTheme {
            Box(Modifier.size(360.dp, 600.dp)) { LibraryShelfView(listOf(b), null, LibrarySort.RECENCY, {},
                onOpen = { opened++ }, onReview = { reviewed++ }, exportCanonical = { exported++ }) }
        } }
        val card = compose.onNodeWithTag(LibraryContract.cardTestTag(b.bookId))
        card.performClick()
        compose.mainClock.advanceTimeBy(500)
        card.assertIsSelected()
        compose.runOnIdle { assertEquals(0, opened) }
        card.performTouchInput { doubleClick() }
        compose.runOnIdle { assertEquals(1, opened) }
        card.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, reviewed); assertEquals(1, opened) }
        compose.onNodeWithContentDescription(LibraryContract.optionsDescription(b.bookId)).performClick()
        compose.onNodeWithContentDescription(LibraryContract.exportDescription(b.editionId!!)).performClick()
        compose.runOnIdle { assertEquals(1, exported); assertEquals(1, reviewed); assertEquals(1, opened) }
    }

    @Test fun groupedEntryStartsCollapsedTapsExpandAndResortingFollowsSelectedHeadingThenBook() {
        val books = (0..35).map { book(it, if (it in 32..34) "Gentle, Mary" else "Writer $it") }
        val target = books[34]
        compose.setContent { MaterialTheme { Box(Modifier.size(360.dp, 600.dp)) {
            LibraryShelfView(books, "Import complete", LibrarySort.RECENCY, {}, {}, {})
        } } }
        val tag = LibraryContract.cardTestTag(target.bookId)
        compose.onNodeWithTag(LibraryContract.SHELF_TEST_TAG).performScrollToKey("book:${target.bookId}")
        compose.onNodeWithTag(tag).performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag(tag).assertIsSelected()
        compose.onNodeWithTag("library-sort-author").performClick()
        compose.onNodeWithTag(tag).assertDoesNotExist()
        val authorTag = "library-author:${AuthorNames.parse(target.author).groupKey}"
        compose.onNodeWithTag(authorTag).assertIsDisplayed().performClick()
        compose.onNodeWithTag(LibraryContract.SHELF_TEST_TAG).performScrollToKey("book:${target.bookId}")
        compose.onNodeWithTag(tag).assertIsSelected()
        compose.onNodeWithTag("library-sort-title").performClick()
        compose.onNodeWithTag(tag).assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("library-sort-author").performClick()
        compose.onNodeWithTag(tag).assertDoesNotExist()
        compose.onNodeWithTag(authorTag).assertIsDisplayed()
    }

    @Test fun headerKeepsCountAndAllThreeChoicesInTheExistingHeight() {
        compose.setContent { MaterialTheme { Box(Modifier.size(360.dp, 600.dp)) {
            LibraryShelfHeader(59)
        } } }
        compose.onNodeWithText("59 books").assertIsDisplayed()
        compose.onNodeWithText("on this device", substring = true).assertDoesNotExist()
        listOf("title", "author", "recency").forEach {
            compose.onNodeWithTag("library-sort-$it").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        val title = compose.onNodeWithTag("library-sort-title").getUnclippedBoundsInRoot()
        val author = compose.onNodeWithTag("library-sort-author").getUnclippedBoundsInRoot()
        assertEquals(title.top, author.top)
    }

    @Test fun largeTextUsesAccessibleCompactSortMenu() {
        var chosen: LibrarySort? = null
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
            MaterialTheme { Box(Modifier.size(360.dp, 600.dp)) { LibraryShelfHeader(59, onSortChange = { chosen = it }) } }
        } }
        compose.onNodeWithTag("library-sort-menu").assertIsDisplayed().performClick()
        compose.onNodeWithTag("library-sort-author").performClick()
        compose.runOnIdle { assertEquals(LibrarySort.AUTHOR, chosen) }
    }

    @Test fun reviewTabsPreserveIndependentDraftsForOneSave() {
        var bookText by mutableStateOf("Book original")
        var authorText by mutableStateOf("Author original")
        var saves = 0
        compose.setContent { MaterialTheme { LibraryReviewDialog("Book", "Mary Gentle", bookText, authorText,
            false, false, null, { bookText = it }, { authorText = it }, { saves++ }, {}) } }
        compose.onNodeWithTag("library-review-text").assertTextEquals("Book original")
            .performTextReplacement("Book edited")
        compose.onNodeWithTag("library-review-author-tab").performClick()
        compose.onNodeWithTag("library-review-text").assertTextEquals("Author original")
            .performTextReplacement("Author edited")
        compose.onNodeWithTag("library-review-book-tab").performClick()
        compose.onNodeWithTag("library-review-text").assertTextEquals("Book edited")
        compose.onNodeWithTag("library-review-save").performClick()
        compose.runOnIdle { assertEquals("Author edited", authorText); assertEquals(1, saves) }
    }

    @Test fun loadingDisablesEditingAndSavingFailureStaysVisibleWithDrafts() {
        var loading by mutableStateOf(true)
        var status by mutableStateOf<String?>(null)
        compose.setContent { MaterialTheme { LibraryReviewDialog("Book", null, "Draft", "", loading, false, status,
            {}, {}, { status = "Could not save; your draft is still here." }, {}) } }
        compose.onNodeWithTag("library-review-text").assertIsNotEnabled()
        compose.onNodeWithTag("library-review-save").assertIsNotEnabled()
        compose.onNodeWithTag("library-review-author-tab").assertIsNotEnabled()
        compose.runOnIdle { loading = false }
        compose.onNodeWithTag("library-review-save").performClick()
        compose.onNodeWithTag("library-review-text").assertTextEquals("Draft")
        compose.onNodeWithTag("library-review-status").assertIsDisplayed()
        compose.onNodeWithTag("library-review-dialog").assertExists()
    }
}
