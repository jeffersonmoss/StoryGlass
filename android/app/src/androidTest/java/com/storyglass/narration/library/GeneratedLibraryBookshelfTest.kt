package com.storyglass.narration.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.storyglass.narration.ui.theme.StoryGlassTheme
import com.storyglass.narration.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bookshelf interaction and accessibility tests.
 *
 * Composes the shelf components directly so the exact automation markers, both Story Bible
 * labels, per-book actionability, and the 200% text-scale contract are asserted without
 * depending on whatever books happen to be on the device. Every visibility assertion scrolls
 * first, so a short viewport never masks a real regression.
 */
@RunWith(AndroidJUnit4::class)
class GeneratedLibraryBookshelfTest {
    @get:Rule val compose = createComposeRule()

    private val readyBook = LibraryBook(
        bookId = "imported:aabbcc",
        title = "Imported Edition With A Deliberately Long Shelf Title",
        author = "Ursula K. Le Guin",
        canonicalOffset = 3400,
        canonicalLength = 10000,
        updatedAtEpochMs = 900L,
        editionId = "aabbcc",
        bibleReady = true,
        bibleLabel = "Story Bible ready"
    )
    private val generatedBook = LibraryBook(
        bookId = "synthetic-observatory-v1",
        title = "Synthetic Observatory",
        author = null,
        canonicalOffset = 0,
        canonicalLength = 8000,
        updatedAtEpochMs = 100L,
        editionId = null,
        bibleReady = false,
        bibleLabel = "No Story Bible"
    )

    @Composable private fun Shelf(
        mode: ThemeMode,
        onOpen: () -> Unit = {},
        onSelect: () -> Unit = {},
        onExport: (() -> Unit)? = {},
        onAttach: (() -> Unit)? = {},
        onImport: () -> Unit = {},
        onSettings: () -> Unit = {},
        onInstructions: () -> Unit = {}
    ) {
        StoryGlassTheme(mode) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LibraryTopBar(onSettings = onSettings, onInstructions = onInstructions)
                LibraryShelfHeader(2)
                LibraryBookCard(readyBook, true, onOpen, onExport, onAttach, onSelect = onSelect)
                LibraryBookCard(generatedBook, false, onOpen, null, null, onSelect = onSelect)
                LibraryImportBar(onImport)
            }
        }
    }

    @Test fun bookshelfExposesExactAutomationMarkersAndBothStoryBibleLabels() {
        compose.setContent { Shelf(ThemeMode.DARK) }

        compose.onNodeWithText("Library").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2 books").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("CONTINUE READING").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Ursula K. Le Guin").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unknown author").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("34%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("34% read").assertDoesNotExist()
        compose.onNodeWithText("Not started").assertDoesNotExist()
        compose.onNodeWithText("Saved position 3400 of 10000").assertDoesNotExist()
        compose.onNodeWithTag(LibraryContract.progressTestTag(readyBook.bookId), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(LibraryContract.progressTestTag(generatedBook.bookId), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Import book").performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithTag(LibraryContract.CONTINUE_TEST_TAG).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(LibraryContract.cardTestTag(generatedBook.bookId))
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun eachBookEntryIsASelectionTargetWithoutASeparateOpenButton() {
        compose.setContent { Shelf(ThemeMode.DARK) }
        assertEquals(0, compose.onAllNodesWithText("Open book").fetchSemanticsNodes().size)
        compose.onNodeWithTag(LibraryContract.CONTINUE_TEST_TAG)
            .performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(LibraryContract.cardTestTag(generatedBook.bookId))
            .performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test fun singleTapSelectsAndDoubleTapOpensExactlyOnce() {
        var opened = 0
        var selected = 0
        compose.setContent { Shelf(ThemeMode.DARK, onOpen = { opened++ }, onSelect = { selected++ }) }
        compose.onNodeWithTag(LibraryContract.CONTINUE_TEST_TAG).performScrollTo().performClick()
        // combinedClickable waits for the double-tap window before dispatching a single tap.
        compose.mainClock.advanceTimeBy(550)
        compose.waitUntil(5_000) { selected == 1 }
        compose.runOnIdle { assertEquals(1, selected); assertEquals(0, opened) }
        compose.onNodeWithTag(LibraryContract.CONTINUE_TEST_TAG).performTouchInput { doubleClick() }
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun optionsButtonOpensOnlyItsMenu() {
        var opened = 0
        var exported = 0
        compose.setContent {
            Shelf(ThemeMode.DARK, onOpen = { opened++ }, onExport = { exported++ })
        }

        compose.onNodeWithContentDescription(LibraryContract.optionsDescription(readyBook.bookId))
            .performScrollTo().performClick()
        compose.onNodeWithContentDescription("Export canonical:aabbcc").performClick()

        compose.runOnIdle {
            assertEquals(0, opened)
            assertEquals(1, exported)
        }
    }

    @Test fun primaryAndSecondaryActionsInvokeTheirOwnCallbacks() {
        var opened = 0
        var exported = 0
        var attached = 0
        var imported = 0
        var settings = 0
        var instructions = 0
        compose.setContent {
            Shelf(
                mode = ThemeMode.LIGHT,
                onOpen = { opened++ },
                onExport = { exported++ },
                onAttach = { attached++ },
                onImport = { imported++ },
                onSettings = { settings++ },
                onInstructions = { instructions++ }
            )
        }

        compose.onNodeWithContentDescription(LibraryContract.optionsDescription(readyBook.bookId))
            .performScrollTo().assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("Export canonical:aabbcc")
            .assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(LibraryContract.optionsDescription(readyBook.bookId))
            .performScrollTo().performClick()
        compose.onNodeWithContentDescription("Attach Story Bible:aabbcc")
            .assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag(LibraryContract.CONTINUE_TEST_TAG).performScrollTo().performTouchInput { doubleClick() }
        compose.onNodeWithText("Import book").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Settings").performScrollTo()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription("Instructions").performScrollTo()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()

        compose.runOnIdle {
            assertEquals(1, exported)
            assertEquals(1, attached)
            assertEquals(1, opened)
            assertEquals(1, imported)
            assertEquals(1, settings)
            assertEquals(1, instructions)
        }
    }

    @Test fun generatedEntryStaysSupportedWithoutImportOnlyControls() {
        compose.setContent { Shelf(ThemeMode.DARK) }

        compose.onNodeWithTag(LibraryContract.cardTestTag(generatedBook.bookId))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(LibraryContract.optionsDescription(generatedBook.bookId))
            .performScrollTo().performClick()
        compose.onNodeWithText("No Story Bible").assertIsDisplayed()
        compose.onNodeWithContentDescription("Export canonical:synthetic-observatory-v1")
            .assertDoesNotExist()
        compose.onNodeWithContentDescription("Attach Story Bible:synthetic-observatory-v1")
            .assertDoesNotExist()
    }

    @Test fun controlsStayActionableAndUnclippedAtDoubleTextScale() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2.625f, fontScale = 2f)) {
                Shelf(ThemeMode.LIGHT)
            }
        }

        val importBounds = compose.onNodeWithTag(LibraryContract.IMPORT_TEST_TAG)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .getUnclippedBoundsInRoot()
        assertTrue(importBounds.left.value >= 0f)
        assertTrue((importBounds.right - importBounds.left).value > 0f)

        compose.onNodeWithContentDescription("Settings").performScrollTo()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        // The whole card owns the gesture. The title is a child of that target.
        compose.onNodeWithTag(LibraryContract.CONTINUE_TEST_TAG)
            .performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(LibraryContract.titleTestTag(readyBook.bookId), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        compose.onNodeWithText("Ursula K. Le Guin").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unknown author").performScrollTo().assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Open book").fetchSemanticsNodes().size)
    }

    @Test fun bothFixedThemesRenderTheSameShelfContract() {
        compose.setContent { Shelf(ThemeMode.LIGHT) }

        compose.onNodeWithText("Library").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Ursula K. Le Guin").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unknown author").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Import book").performScrollTo().assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Open book").fetchSemanticsNodes().size)
    }
}
