package com.praveen.ridernotes.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

class DesktopScrollPanesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun folderAndContentScrollbarsDragIndependently() {
        val folders = ScrollState(0)
        val points = LazyListState()
        compose.setContent {
            MaterialTheme {
                Row(Modifier.size(width = 560.dp, height = 340.dp)) {
                    DesktopScrollColumn(
                        label = "Topic folders scrollbar",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        state = folders
                    ) {
                        repeat(40) { index -> Box(Modifier.fillMaxWidth().height(32.dp)) { Text("Folder $index") } }
                    }
                    DesktopLazyColumn(
                        label = "Topic points scrollbar",
                        modifier = Modifier.weight(2f).fillMaxHeight(),
                        state = points
                    ) {
                        items(40) { index -> Box(Modifier.fillMaxWidth().height(32.dp)) { Text("Point $index") } }
                    }
                }
            }
        }

        fun drag(label: String) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed().performMouseInput {
                moveTo(Offset(center.x, 8f))
                press()
                moveTo(Offset(center.x, center.y))
                release()
            }
        }

        drag("Topic folders scrollbar")
        compose.waitUntil(5_000) { folders.value > 0 }
        val folderOffset = compose.runOnIdle {
            assertEquals(0, points.firstVisibleItemIndex)
            folders.value
        }
        drag("Topic points scrollbar")
        compose.waitUntil(5_000) { points.firstVisibleItemIndex > 0 }
        compose.runOnIdle { assertEquals(folderOffset, folders.value) }
    }
}
