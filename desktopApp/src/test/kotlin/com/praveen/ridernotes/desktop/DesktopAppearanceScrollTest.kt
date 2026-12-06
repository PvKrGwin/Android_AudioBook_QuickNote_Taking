package com.praveen.ridernotes.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.praveen.ridernotes.appearance.ThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DesktopAppearanceScrollTest {
    private fun DesktopComposeUiTest.openScienceGallery() {
        val prefs = PcReadingPreferences()
        val currentCategory = ThemeCatalog.find(prefs.settings.themeId).category
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPcReading provides prefs) { PcAppearanceDialog {} }
            }
        }
        // Start from a known category without changing the locally saved theme.
        onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        onNodeWithText("$currentCategory ▾").performClick()
        onNodeWithText("Indian science & mathematics").performScrollTo().performClick()
        onNode(hasScrollToIndexAction()).performScrollToIndex(0)
    }

    private fun DesktopComposeUiTest.dragToBottom(label: String) {
        val bar = onNodeWithContentDescription(label).assertIsDisplayed()
        bar.performMouseInput {
            moveTo(Offset(center.x, 5f))
            press()
        }
        // Let rows of different heights be measured between mouse movements, as during a real drag.
        for (step in 1..12) {
            bar.performMouseInput { moveTo(Offset(center.x, 5f + (height - 6f) * step / 12f)) }
            waitForIdle()
        }
        bar.performMouseInput { release() }
        waitForIdle()
    }

    @Test
    fun galleryAcceptsWheelAndCategoryChoicesHaveADraggableScrollbar() = runDesktopComposeUiTest(1100, 800) {
        openScienceGallery()
        val firstCard = onNodeWithText("Jagadish Chandra Bose", useUnmergedTree = true)
        val initialY = firstCard.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        firstCard.performMouseInput { moveTo(center); scroll(2f) }
        waitForIdle()
        val currentY = onAllNodesWithText("Jagadish Chandra Bose", useUnmergedTree = true)
            .fetchSemanticsNodes().singleOrNull()?.boundsInRoot?.top
        assertTrue(currentY == null || currentY < initialY)
        // Move the thumb from its known starting position after testing the wheel.
        onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        dragToBottom("Theme gallery scrollbar")
        onNodeWithText("Madhava of Sangamagrama").assertIsDisplayed()
        onNodeWithText("Indian science & mathematics ▾").performClick()
        dragToBottom("Theme categories scrollbar")
        onNodeWithText("Personal artwork").assertIsDisplayed().performClick()
        onNodeWithText("Personal artwork ▾").assertIsDisplayed()
    }

    @Test
    fun shortWindowCanRevealCompleteImportButtonsAndCredits() = runDesktopComposeUiTest(600, 370) {
        openScienceGallery()
        onNodeWithText("Done").assertIsDisplayed()
        dragToBottom("Theme gallery scrollbar")
        onNodeWithText("Artwork credits").assertIsDisplayed().performClick()
        onNodeWithContentDescription("Artwork credits scrollbar").assertIsDisplayed()
        onNodeWithText("Back").performClick()
        onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        dragToBottom("Theme gallery scrollbar")
        val importLabels = listOf(
            onNodeWithText("Use my painting / image"),
            onNode(hasText("AI artwork pack", substring = true) and hasClickAction())
        )
        for (button in importLabels) {
            button.performScrollTo().assertIsDisplayed()
            val clipped = button.getBoundsInRoot()
            val full = button.getUnclippedBoundsInRoot()
            assertEquals((full.bottom - full.top).value, (clipped.bottom - clipped.top).value, 1f)
        }
        onNodeWithText("Done").assertIsDisplayed()
    }
}
