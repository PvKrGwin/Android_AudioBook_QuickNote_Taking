package com.praveen.ridernotes.recording

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class WakeSourceCheckTest {
    private val n = 23680
    private val at = 9600
    private val dip = WakeDip(at, 120, n, 13, 11)
    private fun tone(hz: Double, i: Int) = sin(2 * PI * hz * i / 16000)

    @Test fun onlyConfirmedActualChangesWithinTheExactLiveWindowAreUsable() {
        val tracker = WakeDipTracker()
        assertNull(tracker.snapshot(1400, n))
        val first = tracker.begin(13, 11, 1000)
        assertNull(tracker.snapshot(1100, n))
        first.verify(false, 1120)
        assertNull(tracker.snapshot(1500, n))
        assertEquals("unconfirmed", tracker.summary(1500).getString("status"))
        val second = tracker.begin(13, 11, 2000)
        first.end()
        second.verify(true, 2120)
        assertNull(tracker.snapshot(2119, n))
        assertEquals(dip, tracker.snapshot(2880, n))
        assertNull(tracker.snapshot(3500, n))
        assertNull(tracker.snapshot(4000, n))
        second.end()
        assertNull(tracker.snapshot(2980, n))
        assertEquals("ended", tracker.summary(2980).getString("status"))
        assertTrue(tracker.summary(2980).getBoolean("verified"))
    }

    @Test fun resetInvalidatesDelayedConfirmationAndReusedTimestamp() {
        val tracker = WakeDipTracker()
        val stale = tracker.begin(13, 11, 1000)
        tracker.reset()
        stale.verify(true, 1120)
        assertNull(tracker.snapshot(1500, n))
        val valid = tracker.begin(13, 11, 1000)
        stale.verify(true, 1120)
        assertNull(tracker.snapshot(1500, n))
        valid.verify(true, 1120)
        assertNotNull(tracker.snapshot(1500, n))
        tracker.reset()
        assertEquals("no_dip", tracker.summary(1500).getString("status"))
    }

    @Test fun levelChangeAloneNeverFiltersAudio() {
        val x = FloatArray(n) { (.07 * tone(1250.0, it)).toFloat() }
        val log = JSONObject()
        assertSame(x, WakeSourceCheck.suppress(x, null, log))
        assertSame(x, WakeSourceCheck.suppress(x, dip.copy(size = 16000), log))
        assertSame(x, WakeSourceCheck.suppress(x, dip.copy(sample = 100), log))
        assertEquals("insufficient_pre", log.getString("dipStatus"))
        assertSame(x, WakeSourceCheck.suppress(x, dip.copy(sample = n - 160), log))
        assertEquals("insufficient_post", log.getString("dipStatus"))
        assertSame(x, WakeSourceCheck.suppress(x, dip, log))
        assertEquals("no_consistent_drop", log.getString("dipStatus"))
        assertEquals(0, log.getInt("dipBands"))
    }

    @Test fun measuredDipAttenuatesOnlyTheFallingBandOnAnIsolatedCopy() {
        val x = FloatArray(n) { i ->
            ((if (i < at) .08 else .02) * tone(1250.0, i) + .08 * tone(3000.0, i)).toFloat()
        }
        val original = x.copyOf()
        val log = JSONObject()
        val y = WakeSourceCheck.suppress(x, dip, log)
        assertNotSame(x, y)
        assertArrayEquals(original, x, 0f)
        assertEquals("estimated", log.getString("dipStatus"))
        assertEquals(9, log.getJSONArray("dipBeforeDb").length())
        assertEquals(12.0, log.getJSONArray("dipDropDb").getDouble(5), .3)
        assertEquals(4.0, log.getJSONArray("dipAttenuationDb").getDouble(5), .01)
        assertEquals(0.0, log.getJSONArray("dipAttenuationDb").getDouble(7), .01)
        fun amplitude(a: FloatArray, hz: Double) = (at + 2400 until at + 4000).sumOf { a[it] * tone(hz, it) }
        assertEquals(.63, amplitude(y,1250.0) / amplitude(x,1250.0), .03)
        assertEquals(1.0, amplitude(y,3000.0) / amplitude(x,3000.0), .01)
        assertEquals(x.first(), y.first(), 0f)
        assertEquals(x.last(), y.last(), 0f)
    }

    @Test fun stableSeparateArrivalDirectionsVetoStitchedWords() {
        val random = Random(82)
        val a = FloatArray(16000) { random.nextFloat() * .2f - .1f }
        fun check(lag: Int, expected: String, allowed: Boolean) {
            val b = FloatArray(a.size) { i -> a[(i - if (i < 8000) 3 else lag).coerceIn(a.indices)] }
            val clip = WakeEnhancementWindow.Clip(a, b, 10, true)
            val log = JSONObject()
            assertEquals(allowed, WakeSourceCheck.continuous(a, 0, 8000, a.size, clip, log))
            assertEquals(expected, log.getString("sourceContinuity"))
        }
        check(3, "same_direction", true)
        check(-2, "different_directions", false)
    }

    @Test fun monoFallbackDistinguishesUnclearAndConflictingVoicedSections() {
        fun check(freq: Double, expected: String, allowed: Boolean) {
            val x = FloatArray(16000) { i -> (.15 * tone(if (i < 8000) 125.0 else freq, i)).toFloat() }
            val log = JSONObject()
            val ok = WakeSourceCheck.continuous(x, 0, 8000, x.size, null, log)
            assertEquals(log.toString(), allowed, ok)
            assertEquals(expected, log.getString("sourceContinuity"))
        }
        check(125.0, "mono_consistent", true)
        check(4000.0 / 12, "mono_conflict", false)
        val log = JSONObject()
        assertTrue(WakeSourceCheck.continuous(FloatArray(16000), 0, 8000, 16000, null, log))
        assertEquals("uncertain", log.getString("sourceContinuity"))
    }
}
