package com.praveen.ridernotes.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.praveen.ridernotes.common.LocalDialogScrollColumn
import com.praveen.ridernotes.common.MediaRetentionSettings
import com.praveen.ridernotes.common.MediaStorageDialog
import com.praveen.ridernotes.common.TranscriptEditor
import com.praveen.ridernotes.common.TranscriptLine
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DesktopOverflowTest {
    @Test
    fun narrowSplitPaneKeepsReadingSpaceAndHorizontalActionsCanBeDragged() =
        runDesktopComposeUiTest(680, 400) {
            val state = ScrollState(0)
            val selected = mutableStateOf(false)
            setContent {
                MaterialTheme {
                    DesktopSplitPane(520.dp) { sidebar ->
                        Box(Modifier.width(sidebar).fillMaxHeight())
                        Column(Modifier.weight(1f).testTag("reading")) {
                            DesktopScrollRow("Row scrollbar", state = state) {
                                repeat(12) { index ->
                                    TextButton(onClick = { if (index == 11) selected.value = true }) {
                                        Text("Action $index")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val reading = onNodeWithTag("reading").getBoundsInRoot()
            assertTrue((reading.right - reading.left) >= 279.dp)
            onNodeWithContentDescription("Row scrollbar").assertIsDisplayed().performMouseInput {
                moveTo(Offset(5f, center.y))
                press()
                moveTo(Offset(width - 1f, center.y))
                release()
            }
            waitUntil { state.value == state.maxValue }
            onNodeWithText("Action 11").assertIsDisplayed().performClick()
            runOnIdle { assertTrue(selected.value) }
        }

    @Test
    fun moreMenuSupportsWheelAndDraggingToLastActionInAShortWindow() =
        runDesktopComposeUiTest(680, 360) {
            val open = mutableStateOf(true)
            val chosen = mutableStateOf(-1)
            setContent {
                MaterialTheme {
                    Box {
                        Text("More")
                        DesktopOverflowMenu(open.value, { open.value = false }, 7) {
                            repeat(7) { index ->
                                DropdownMenuItem(text = { Text("Menu item $index") }, onClick = {
                                    chosen.value = index
                                    open.value = false
                                })
                            }
                        }
                    }
                }
            }
            val first = onNodeWithText("Menu item 0").assertIsDisplayed()
            val top = first.fetchSemanticsNode().boundsInRoot.top
            first.performMouseInput { moveTo(center); scroll(1f) }
            waitForIdle()
            val after = first.fetchSemanticsNode().boundsInRoot
            assertTrue(after.isEmpty || after.top < top || after.height < 48f)
            // Return to the start so the grab begins inside the thumb.
            onNodeWithText("Menu item 0").performScrollTo()
            onNodeWithContentDescription("More menu scrollbar").assertIsDisplayed().performMouseInput {
                moveTo(Offset(center.x, 5f))
                press()
                moveTo(Offset(center.x, height - 1f))
                release()
            }
            waitForIdle()
            onNodeWithText("Menu item 6").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(6, chosen.value) }
        }

    @Test
    fun formBodyScrollsAndCommitAndCancelStayVisible() = runDesktopComposeUiTest(680, 370) {
        val completed = mutableStateOf(false)
        setContent {
            MaterialTheme {
                DesktopFormDialog(onDismissRequest = {}, title = { Text("Edit point") },
                    text = { Column { repeat(24) { Text("Entry $it", Modifier.height(40.dp)) } } },
                    confirmButton = { TextButton(onClick = { completed.value = true }) { Text("Save") } },
                    dismissButton = { TextButton(onClick = {}) { Text("Cancel") } })
            }
        }
        onNodeWithText("Save").assertIsDisplayed()
        onNodeWithContentDescription("Dialog content scrollbar").assertIsDisplayed().performMouseInput {
            moveTo(Offset(center.x, 5f))
            press()
            moveTo(Offset(center.x, height - 1f))
            release()
        }
        waitForIdle()
        onNodeWithText("Entry 23").assertIsDisplayed()
        onNodeWithText("Cancel").assertIsDisplayed()
        onNodeWithText("Save").assertIsDisplayed().performClick()
        runOnIdle { assertTrue(completed.value) }
    }

    @Test
    fun mediaStorageAndTranscriptEditorKeepTheirFinalActionsVisible() = runDesktopComposeUiTest(680, 390) {
        val showStorage = mutableStateOf(true)
        val downloaded = mutableStateOf(false)
        val segments = List(24) { index -> TranscriptLine(index * 1000L, (index + 1) * 1000L, "Segment $index") }
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDialogScrollColumn provides { label, modifier, arrangement, body ->
                    DesktopScrollColumn(label, modifier, verticalArrangement = arrangement, content = body)
                }) {
                    if (showStorage.value) {
                        MediaStorageDialog(MediaRetentionSettings(enabled = true), List(20) { "Statistic $it" },
                            "Complete", false, "Unmetered", "Any network", onSave = {}, onRun = {},
                            onDownloadAll = { downloaded.value = true }, onDismiss = { showStorage.value = false },
                            scrollSecondaryActions = true)
                    } else {
                        TranscriptEditor(segments, segments, false, onSave = { null }, onDismiss = {})
                    }
                }
            }
        }
        fun dragEnd(label: String) {
            onNodeWithContentDescription(label).assertIsDisplayed().performMouseInput {
                moveTo(Offset(center.x, 5f))
                press()
                moveTo(Offset(center.x, height - 1f))
                release()
            }
            waitForIdle()
        }
        onNodeWithText("Save").assertIsDisplayed()
        dragEnd("Media storage scrollbar")
        onNodeWithText("Download all media").assertIsDisplayed().performClick()
        runOnIdle { assertTrue(downloaded.value) }
        onNodeWithText("Close").assertIsDisplayed().performClick()
        onNodeWithText("Cancel").assertIsDisplayed()
        dragEnd("Transcript editor scrollbar")
        onNodeWithText("Segment 23").assertIsDisplayed()
        onNodeWithText("Save edits").assertIsDisplayed()
    }
}
