package com.praveen.ridernotes.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TopicActionStripTest {
    @Test fun backgroundCoversOnlyTheActions() = runDesktopComposeUiTest(600, 200) {
        val panel = Color(0xFF202C3D)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(surfaceContainer = panel)) {
                Box(Modifier.size(480.dp, 48.dp).background(Color.Magenta).testTag("wallpaper")) {
                    TopicActionStrip("Topic controls") { Spacer(Modifier.size(144.dp, 48.dp)) }
                }
            }
        }
        val image = onNodeWithTag("wallpaper").captureToImage().toPixelMap()
        assertEquals(panel.toArgb(), image[image.width / 6, image.height / 2].toArgb())
        assertEquals(Color.Magenta.toArgb(), image[image.width * 3 / 4, image.height / 2].toArgb())
    }

    @Test fun narrowWindowKeepsLastActionReachable() = runDesktopComposeUiTest(460, 200) {
        val selected = mutableStateOf(false)
        setContent {
            MaterialTheme {
                TopicActionStrip("Topic controls") {
                    Spacer(Modifier.size(600.dp, 48.dp))
                    TextButton(onClick = { selected.value = true }) { Text("Last action") }
                }
            }
        }
        onNodeWithContentDescription("Topic controls").assertIsDisplayed()
        onNodeWithText("Last action").performScrollTo().assertIsDisplayed().performClick()
        runOnIdle { assertTrue(selected.value) }
    }
}
