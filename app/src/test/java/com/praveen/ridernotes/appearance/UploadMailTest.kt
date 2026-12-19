package com.praveen.ridernotes.appearance

import androidx.compose.ui.geometry.Rect
import com.praveen.ridernotes.cloud.CloudSyncManager.SyncState
import com.praveen.ridernotes.common.LetterTravelMs
import com.praveen.ridernotes.common.MailDurationMs
import com.praveen.ridernotes.common.UploadMailState
import com.praveen.ridernotes.common.letterStartMs
import com.praveen.ridernotes.common.uploadMailRoute
import org.junit.Assert.*
import org.junit.Test

class UploadMailTest {
    @Test fun onlyGreenCompletionWithMotionEnabledCanAnimate() {
        SyncState.entries.forEach { state ->
            assertEquals(state == SyncState.COMPLETED, canAnimateUpload(state, true))
            assertFalse(canAnimateUpload(state, false))
        }
    }

    @Test fun measuringOrReopeningGreenDoesNotReplayAndStaleCleanupCannotCancelANewDelivery() {
        val state = UploadMailState()
        val green = Rect(8f, 90f, 298f, 138f)
        state.measure(green, false)
        assertNull(state.request)
        state.show()
        val first = requireNotNull(state.request)
        state.measure(green, false)
        assertSame(first, state.request)
        state.show()
        val next = requireNotNull(state.request)
        state.finish(first)
        assertSame(next, state.request)
        state.finish(next)
        state.measure(green, false)
        assertNull(state.request)
        state.show()
        state.cancel()
        assertNull(state.request)
    }

    @Test fun allEnvelopesLeaveTheButtonEdgeAndReachTheSameSlotBeforeFade() {
        for (density in listOf(1f, 2f, 3.5f)) {
            val green = Rect(8f * density, 96f * density, 287f * density, 146f * density)
            val route = requireNotNull(uploadMailRoute(360f * density, 790f * density, density, green))
            assertEquals(green.center.x, route.start.x, .01f)
            assertEquals(green.bottom, route.start.y, .01f)
            assertTrue(route.slot.y - 70f * route.unit > green.bottom)
            assertTrue(route.slot.x + 55f * route.unit < 360f * density)
            for (i in 0..2) {
                assertEquals(route.start, route.letter(0f, i))
                assertEquals(route.slot.x, route.letter(1f, i).x, .001f)
                assertEquals(route.slot.y, route.letter(1f, i).y, .001f)
                for (frame in 1..100) {
                    val p = route.letter(frame / 100f, i)
                    assertTrue(p.y > green.bottom && p.x in 0f..360f * density)
                }
                assertTrue(letterStartMs(i) + LetterTravelMs < MailDurationMs - 400)
            }
        }
        assertTrue(MailDurationMs in 2_000..2_500)
    }

    @Test fun avoidButtonsAndWindowEdgesInShortOrScrolledLayouts() {
        val anchor = Rect(125f, 230f, 652f, 286f)
        val up = requireNotNull(uploadMailRoute(700f, 320f, 1f, anchor))
        assertEquals(anchor.top, up.start.y, .01f)
        assertTrue(up.slot.y + 90f * up.unit < anchor.top)
        assertTrue(up.slot.y - 70f * up.unit > 0f)
        val lower = Rect(14f, 350f, 375f, 396f)
        val upper = Rect(8f, 90f, 298f, 138f)
        val between = requireNotNull(uploadMailRoute(390f, 844f, 1f, upper, lower))
        assertTrue(between.slot.y + 90f * between.unit < lower.top)
        assertTrue(between.slot.y - 70f * between.unit > upper.bottom)
        assertNull(uploadMailRoute(200f, 100f, 1f, anchor))
        assertNull(uploadMailRoute(390f, 844f, 1f, Rect.Zero))
        assertNull(uploadMailRoute(390f, 40f, 1f, Rect(0f, 0f, 390f, 40f)))
    }
}
