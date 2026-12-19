package com.praveen.ridernotes.topics

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicPointHeaderTest {
    @Test fun normalPhoneWidthKeepsAllActionsBesideTheHeading() {
        // A 360dp display minus the 8dp screen and 9dp comfort card insets per side.
        assertFalse(pointHeaderNeedsControlRow(326.dp, 1f))
        assertFalse(pointHeaderNeedsControlRow(322.dp, 1f))
    }

    @Test fun narrowScreensOrMagnifiedTextStillHaveSpaceForTheHeading() {
        assertTrue(pointHeaderNeedsControlRow(286.dp, 1f))
        assertTrue(pointHeaderNeedsControlRow(326.dp, 1.38f))
        assertFalse(pointHeaderNeedsControlRow(500.dp, 2f))
    }
}
