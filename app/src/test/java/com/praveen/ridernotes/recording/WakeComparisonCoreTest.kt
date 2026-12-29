package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceSignatureRoute
import com.praveen.ridernotes.voice.VoiceWakeAddress
import com.praveen.ridernotes.voice.WakeTrajectory
import com.praveen.ridernotes.voice.WakeTrajectoryDsp
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class WakeComparisonCoreTest {
    private val core = WakeComparisonCore
    private val hey = VoiceWakeAddress.HEY
    private val hit = WakeSpan(hey, 3_200, 9_600)
    private fun tone(size: Int = 12_800) = FloatArray(size) { (.08 * sin(2 * PI * it * 250 / 16_000)).toFloat() }

    /** Explicit scripted responses make it possible to disagree between
     * independent calls without relying on the Android native models. */
    private class Models(vararg val hits: WakeSpan?) : ComparisonModels {
        var vad: (FloatArray) -> ShadowSpeech? = { ShadowSpeech(.9f, true) }
        var enrolled = emptyMap<VoiceWakeAddress, List<WakeTrajectory>>()
        var acceptSpeaker = true
        var speakerInput: FloatArray? = null
        var speakerBuffer: FloatArray? = null
        val calls = mutableListOf<FloatArray>()
        override fun speech(pcm: FloatArray) = vad(pcm)
        override fun keyword(pcm: FloatArray): WakeSpan? {
            calls.add(pcm)
            return hits.getOrNull(calls.lastIndex)
        }
        override fun templates() = enrolled
        override fun speaker(address: VoiceWakeAddress, pcm: FloatArray): ShadowSpeaker {
            speakerInput = pcm.copyOf()
            speakerBuffer = pcm
            return ShadowSpeaker(acceptSpeaker, "Test verdict")
        }
    }

    @Test fun rejectStaleMissingNonMonotonicAndFlushOnlyTimestamps() {
        fun read(vararg times: Float) = WakeSpan.read("hey_wake", times, 32_000L)
        assertEquals(WakeSpan(hey, 8_000, 16_000), read(.5f, 1f))
        assertNull(read(.5f))
        assertNull(read(.5f, .99f))
        assertNull(read(-.1f, 1f))
        assertNull(read(.5f, Float.NaN))
        assertNull(read(.6f, 1.2f, 1f))
        assertNull(read(.1f, 1.6f))
        assertNull(read(1.2f, 2.01f))
        assertNull(WakeSpan.read("hey_back", floatArrayOf(.5f, 1f), 32_000L))
        assertTrue(core.offsets(3199).isEmpty())
        assertTrue(core.offsets(80_001).isEmpty())
        assertEquals(listOf(0), core.offsets(3200))
        assertEquals(listOf(0, 11520, 23040, 34560, 46080, 56320), core.offsets(80_000))
    }

    @Test fun silenceOrUnavailableVadNeverStartsRecognition() {
        val models = Models(hit)
        models.vad = { ShadowSpeech(.01f, false) }
        assertEquals("no_speech", core.trial(FloatArray(16_000), models, true).status)
        models.vad = { null }
        assertEquals("vad_unavailable", core.trial(tone(), models, true).status)
        assertTrue(models.calls.isEmpty())
        assertNull(models.speakerInput)
    }

    @Test fun sixQuietFramesCanScheduleASecondPassWithoutAmplifyingTheOriginal() {
        val soft = FloatArray(6400) { i -> if (i / 320 in 4..9) (if (i % 2 == 0) .001f else -.001f) else 0f }
        val original = soft.copyOf()
        val models = Models()
        val inputs = mutableListOf<FloatArray>()
        models.vad = { pcm ->
            inputs.add(pcm)
            if (pcm.max() > .005f) ShadowSpeech(.90f, true) else ShadowSpeech(.2f, false)
        }
        val result = core.trial(soft, models, false)
        assertEquals("no_keyword", result.status)
        assertEquals(18.0, result.json.getDouble("preVadGainDb"), .001)
        assertFalse(result.json.getBoolean("originalSpeech"))
        assertTrue(result.json.getBoolean("speech"))
        assertArrayEquals(original, soft, 0f)
        assertSame(soft, models.calls.first())
        assertTrue(inputs.last().all { it == 0f })
        assertTrue(models.calls.last().all { it == 0f })
        assertEquals(0.0, core.gainDb(soft.copyOf().apply { fill(0f, 4 * 320, 5 * 320) }), 0.0)
        // The last incomplete frame is excluded from RMS, but its peak
        // must still limit any candidate gain.
        val spike = soft + .75f
        val gain = core.gainDb(spike)
        assertTrue(gain > 0 && spike.maxOf { abs(it) } * 10.0.pow(gain / 20) <= .950001)
        assertEquals(0.0, core.gainDb(soft + .96f), 0.0)
        assertEquals(0.0, core.gainDb(soft + Float.NaN), 0.0)
    }

    @Test fun shiftedConfirmationRequiresSameNameAndSameAudio() {
        val x = tone()
        val shifted = hit.shifted(core.SHIFT)
        val matching = Models(hit, shifted)
        val ok = core.trial(x, matching, false)
        assertTrue(ok.confirmed)
        assertTrue(ok.json.getBoolean("shiftAgrees"))
        assertFalse(ok.json.getBoolean("bothPaths"))
        assertEquals(x.size + core.SHIFT, matching.calls.last().size)
        assertTrue(matching.calls.last().all { it == 0f })
        assertArrayEquals(x.copyOfRange(hit.start - 1920, hit.end + 1920), matching.speakerInput, 0f)
        assertTrue(matching.speakerBuffer!!.all { it == 0f })
        for (repeat in listOf(null, WakeSpan(hey, 0, 3200), shifted.copy(name = VoiceWakeAddress.PANDA))) {
            val models = Models(hit, repeat)
            assertFalse(core.trial(x, models, false).confirmed)
            assertNull(models.speakerInput)
        }
        assertEquals("invalid_timing", core.trial(x, Models(hit.copy(end = x.size + 1)), false).status)
    }

    @Test fun independentKeywordEvidenceCannotOverrideSpeakerOrConflictingDirection() {
        val x = tone()
        val declined = Models(hit, hit, null).apply { acceptSpeaker = false }
        val r = core.trial(x, declined, true)
        assertTrue(r.json.getBoolean("bothPaths"))
        assertFalse(r.json.getBoolean("shiftAgrees"))
        assertEquals("speaker_declined", r.status)
        assertArrayEquals(x.copyOfRange(hit.start - 1920, hit.end + 1920), declined.speakerInput, 0f)
        val conflict = Models(hit, hit.copy(name = VoiceWakeAddress.RIDER))
        assertEquals("conflicting_keywords", core.trial(x, conflict, true).status)
        assertNull(conflict.speakerInput)
        val onlyEnhanced = Models(null, hit, null)
        assertEquals("unconfirmed", core.trial(x, onlyEnhanced, true).status)
        assertNull(onlyEnhanced.speakerInput)
    }

    @Test fun maskRequiresDistinctBestTemplateAndNeverProvidesSpeakerEvidence() {
        val x = tone()
        val refs = List(5) { requireNotNull(WakeTrajectoryDsp.extract(x)) }
        val whole = WakeSpan(hey, 0, x.size)
        val models = Models(whole, whole.shifted(core.SHIFT)).apply { enrolled = mapOf(hey to refs) }
        val result = core.trial(x, models, false)
        // A strong match must no longer force a +6 dB mask on loud audio.
        assertFalse(result.json.getBoolean("personalMask"))
        assertEquals(result.json.getDouble("rawPeakDbfs"), result.json.getDouble("processedPeakDbfs"), .001)
        val quiet = FloatArray(x.size) { if (it < 2560) 0f else x[it] / 16 }
        val enrolledQuiet = List(5) { requireNotNull(WakeTrajectoryDsp.extract(quiet)) }
        val m = Models(whole, whole, null).apply { enrolled = mapOf(hey to enrolledQuiet) }
        val soft = core.trial(quiet, m, false)
        assertTrue(soft.json.getBoolean("personalMask"))
        assertTrue(soft.json.getDouble("processedPeakDbfs") > soft.json.getDouble("rawPeakDbfs"))
        val factor = 10.0.pow(soft.json.getDouble("speakerGainDb") / 20).toFloat()
        assertArrayEquals(FloatArray(quiet.size) { quiet[it] * factor }, m.speakerInput, 0f)
        assertTrue(m.calls[1].all { it == 0f })
        assertArrayEquals(x, models.speakerInput, 0f)
        assertTrue(models.calls[1].all { it == 0f })
        val wrong = Models(whole, whole).apply { enrolled = mapOf(VoiceWakeAddress.PANDA to refs) }
        assertEquals("alignment_conflict", core.trial(x, wrong, false).status)
        assertNull(wrong.speakerInput)
        val tied = Models().apply { enrolled = mapOf(hey to refs, VoiceWakeAddress.PANDA to refs) }
        val ambiguous = core.trial(x, tied, false)
        assertFalse(ambiguous.json.getBoolean("personalMask"))
        assertFalse(ambiguous.confirmed)
        assertEquals(0.0, ambiguous.json.getDouble("alignmentMargin"), .0001)
    }

    @Test fun reviewUsesAbsoluteSampleOffsetsAndDoesNotExportPcmOrTemplates() {
        val pcm = tone(core.LENGTH + core.STEP).map { (it * 32768).toInt().toShort() }.toShortArray()
        val copy = pcm.copyOf()
        val models = Models(null, hit, hit.shifted(core.SHIFT))
        val review = WakeComparisonReview.analyze(pcm, models, false)
        assertEquals("comparison_only", review.getString("mode"))
        assertEquals("confirmed", review.getString("decision"))
        assertEquals(core.STEP, review.getInt("selectedWindowStartSample"))
        assertEquals(920.0, review.getDouble("firstTokenMs"), 0.0)
        assertEquals(1320.0, review.getDouble("lastTokenMs"), 0.0)
        val signal = review.getJSONObject("localizedSignal")
        assertEquals("comparison_keyword_tokens", signal.getString("regionSource"))
        assertEquals(400.0, signal.getDouble("durationMs"), 0.0)
        val rows = review.getJSONArray("windows")
        assertEquals(2, rows.length())
        assertEquals(hit.start + core.STEP, rows.getJSONObject(1).getInt("firstTokenSample"))
        assertTrue(models.calls.all { a -> a.all { it == 0f } })
        assertArrayEquals(copy, pcm)
        val report = review.toString()
        assertTrue(report.length < 5000)
        for (name in listOf("pcm", "samples", "frames", "embedding", "templates", "masks"))
            assertFalse(report.contains("\"$name\"", ignoreCase = true))
        val two = Models(hit, hit.shifted(core.SHIFT), hit, hit.shifted(core.SHIFT))
        val competing = WakeComparisonReview.analyze(pcm, two, false)
        assertEquals("multiple_candidates", competing.getString("decision"))
        assertFalse(competing.has("localizedSignal"))
    }

    @Test fun weakEndingsRequireSeparateOpeningEvidenceEvenWhenRepeated() {
        val alias = hit.copy(exactSuffix = false)
        val models = Models(alias, alias.shifted(core.SHIFT))
        val r = core.trial(tone(), models, false)
        assertEquals("weak_opening_for_alias", r.status)
        assertTrue(r.json.getBoolean("shiftAgrees"))
        assertNull(models.speakerInput)
    }

    @Test fun invalidInputNeverReachesTheModel() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, -2f)) {
            val m = Models(hit)
            val r = core.trial(tone().apply { this[42] = bad }, m, true)
            assertEquals("invalid_audio", r.status)
            assertTrue(m.calls.isEmpty())
        }
    }

    @Test fun aRepeatedOpeningWithNoSpeakerMatchCannotPassAHighScore() {
        val m = Models(hit, hit.shifted(core.SHIFT)).apply { acceptSpeaker = false }
        val r = core.trial(tone(), m, false)
        assertEquals("speaker_declined", r.status)
        assertFalse(r.json.getBoolean("speakerVerified"))
        assertTrue(r.json.getDouble("score") >= WakeConfidence.MIN_SCORE)
    }

    private class TestWorker : WakeComparison.Worker {
        override val diagnostic = "phone worker"
        var reads = 0
        var clips = 0
        var closed = false
        override fun reset() { reads = 0 }
        override fun observe(a: ShortArray, b: ShortArray?, count: Int, lag: Int) { reads++ }
        override fun event(pcm: ShortArray): CompletableFuture<JSONObject> {
            clips++
            return CompletableFuture.completedFuture(JSONObject().put("samples", pcm.size))
        }
        override fun close() { closed = true }
    }

    @Test fun bluetoothAndUnknownInputsNeverStartExtraProcessingEvenForManualMisses() {
        var starts = 0
        val gate = WakeComparison { starts++; TestWorker() }
        val block = ShortArray(640)
        repeat(100) {
            gate.observe(block, null, block.size, 0, VoiceSignatureRoute.HEADSET)
        }
        assertTrue(gate.diagnostic.contains("comparison off"))
        for (mic in listOf("HEADSET", "", "OTHER", "unknown", "phone")) {
            assertNull(gate.event(ShortArray(80_000), mic))
        }
        gate.observe(block, null, block.size, 0, null)
        gate.reset()
        gate.close()
        assertEquals(0, starts)
    }

    @Test fun onlyPhoneAudioReachesLiveAndReplayWorkersAcrossHandoffs() {
        val workers = mutableListOf<TestWorker>()
        val gate = WakeComparison { TestWorker().also { workers.add(it) } }
        val block = ShortArray(640)
        val clip = ShortArray(16_000)
        fun input(route: VoiceSignatureRoute?) = gate.observe(block, null, block.size, 0, route)
        repeat(2) { input(VoiceSignatureRoute.PHONE) }
        val first = workers.single()
        assertEquals(2, first.reads)
        assertNull(gate.event(clip, "HEADSET"))
        assertNull(gate.event(clip, "OTHER"))
        assertEquals(0, first.clips)
        val replay = checkNotNull(gate.event(clip, "PHONE"))
        input(VoiceSignatureRoute.HEADSET)
        assertTrue(first.closed)
        assertEquals(2, first.reads)
        assertEquals(clip.size, replay.get().getInt("samples"))
        assertNull(gate.event(clip, "HEADSET"))
        assertNull(gate.event(clip, "PHONE"))
        input(VoiceSignatureRoute.PHONE)
        assertEquals(2, workers.size)
        assertEquals(1, workers.last().reads)
        input(null)
        assertTrue(workers.last().closed)
        gate.close()
        input(VoiceSignatureRoute.PHONE)
        assertEquals(2, workers.size)
    }

    @Test fun rollingStereoBufferDropsOldChannelsOnSourceChangeOrGap() {
        val buffer = ComparisonBuffer()
        val a = ShortArray(640) { 4096 }
        val b = ShortArray(640) { -8192 }
        var now = 0L
        fun add(lag: Int = 4): Boolean {
            now += 40
            return buffer.add(a, if (lag == 0) null else b, a.size, lag, now)
        }
        repeat(36) { assertFalse(add()) }
        assertTrue(add())
        val first = buffer.snapshot()
        assertTrue(first.primary.all { it == .125f })
        assertTrue(first.other!!.all { it == -.25f })
        a.fill(16384)
        repeat(17) { assertFalse(add()) }
        assertTrue(add())
        val second = buffer.snapshot()
        assertEquals(.125f, second.primary.first(), 0f)
        assertEquals(.5f, second.primary.last(), 0f)
        assertFalse(add(0))
        assertEquals(640L, buffer.samples)
        assertTrue(runCatching { buffer.snapshot() }.isFailure)
        repeat(35) { assertFalse(add(0)) }
        assertTrue(add(0))
        val mono = buffer.snapshot()
        assertNull(mono.other)
        assertTrue(mono.primary.all { it == .5f })
        now += 1000
        assertFalse(add(0))
        assertEquals(640L, buffer.samples)
        buffer.reset()
        assertEquals(0L, buffer.samples)
        first.clear()
        second.clear()
        mono.clear()
    }
}
