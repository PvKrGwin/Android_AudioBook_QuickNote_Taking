package com.praveen.ridernotes.transcription

import com.praveen.ridernotes.recording.SavedVoiceNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.ArrayDeque

class TranscriptionBacklogTest {
    @Test
    fun scansDistinctAudioIncludingTopicsWithoutAdmittingTypedOrStoppedNotes() {
        val fixture = Fixture()
        val pc = note("pc", "PENDING")
        val topic = note("topic", "QUEUED", topicOnly = true)
        fixture.access.notes = listOf(pc, topic, pc, note("typed", "PENDING", textOnly = true), note("stopped", "PAUSED"))
        fixture.access.local += fixture.access.notes.map { it.audioFile }

        fixture.backlog.start()
        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)

        assertEquals(listOf(pc.audioFile, topic.audioFile), fixture.access.admitted.map { it.first })
        assertEquals(1, fixture.access.listeners.size)
        assertFalse(fixture.backlog.isBusy())
        assertTrue(fixture.access.everyAdmissionWasOnMain)
        assertTrue(fixture.access.everyLoadWasOnIo)
    }

    @Test
    fun automaticOffStillRecoversLocalPendingButManualCanRestoreAndRetryFailedAudio() {
        val fixture = Fixture()
        val pending = note("local", "PENDING")
        val failed = note("failed", "FAILED")
        val cloud = note("cloud", "PENDING")
        fixture.access.notes = listOf(pending, failed, cloud)
        fixture.access.local += listOf(pending.audioFile, failed.audioFile)
        fixture.access.cloud += cloud.audioFile
        fixture.access.automatic = false

        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)
        assertEquals(listOf(pending.audioFile), fixture.access.admitted.map { it.first })
        assertTrue(fixture.access.restored.isEmpty())

        fixture.backlog.requestScan(manual = true)
        fixture.dispatcher.drain()
        assertEquals(listOf(pending.audioFile, failed.audioFile, cloud.audioFile), fixture.access.admitted.map { it.first })
        assertEquals(listOf(cloud.audioFile), fixture.access.restored)
        assertEquals(listOf(false, true, true), fixture.access.admitted.map { it.second })
    }

    @Test
    fun rechecksFreshMetadataAfterCloudRestoreBeforeAdmission() {
        val fixture = Fixture()
        val cloud = note("cloud", "FAILED")
        fixture.access.notes = listOf(cloud)
        fixture.access.cloud += cloud.audioFile
        fixture.access.onRestore = {
            fixture.access.notes = listOf(cloud.copy(transcriptionStatus = "COMPLETED", transcript = "Already finished"))
        }

        fixture.backlog.start()
        fixture.backlog.requestScan(manual = true)
        fixture.dispatcher.drain()

        assertEquals(listOf(cloud.audioFile), fixture.access.restored)
        assertTrue(fixture.access.enqueueCalls.isEmpty())
    }

    @Test
    fun cloudLockAfterDownloadBlocksAdmissionAndCallbacksUseMainThread() {
        val fixture = Fixture()
        val cloud = note("cloud", "PENDING")
        fixture.access.notes = listOf(cloud)
        fixture.access.cloud += cloud.audioFile
        fixture.access.onRestore = { fixture.writeLocked = true }

        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)

        assertTrue(fixture.access.admitted.isEmpty())
        assertTrue(fixture.backlog.statusMessage().contains("cloud"))
        assertTrue(fixture.callbacksWereOnMain)
        assertTrue(fixture.lockChecksWereOnMain)
    }

    @Test
    fun globalSnapshotHoldAlsoBlocksManualRestoration() {
        val fixture = Fixture()
        val cloud = note("cloud", "PENDING")
        fixture.access.notes = listOf(cloud)
        fixture.access.cloud += cloud.audioFile
        fixture.access.cloudLocked = true

        fixture.backlog.start()
        fixture.backlog.requestScan(manual = true)
        fixture.dispatcher.drain()

        assertTrue(fixture.access.restored.isEmpty())
        assertTrue(fixture.access.admitted.isEmpty())
    }

    @Test
    fun failedDownloadWaitsForEngineDeadlineAndAnExhaustedLedgerStopsAutomaticAttempts() {
        val fixture = Fixture()
        val cloud = note("cloud", "PENDING")
        fixture.access.notes = listOf(cloud)
        fixture.access.cloud += cloud.audioFile
        fixture.access.restoreFails = true
        fixture.access.onRestoreFailure = { file, _ ->
            fixture.access.due[file] = if (fixture.access.failedRestores.size == 1) fixture.dispatcher.now + 60_000L else null
        }

        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)
        assertEquals(1, fixture.access.restored.size)
        repeat(5) { fixture.access.notifyStatus() }
        fixture.dispatcher.advanceBy(250L)
        assertEquals(1, fixture.access.restored.size)

        fixture.dispatcher.advanceBy(59_750L)
        assertEquals(2, fixture.access.restored.size)
        repeat(5) { fixture.access.notifyStatus() }
        fixture.dispatcher.advanceBy(10L * 60L * 60L * 1000L)
        assertEquals(2, fixture.access.restored.size)
        assertTrue(fixture.access.admitted.isEmpty())
    }

    @Test
    fun aManualRequestDuringAutomaticScanIsRetainedAsOneNonInterruptingPass() {
        val fixture = Fixture()
        val failed = note("failed", "FAILED")
        val active = note("active", "TRANSCRIBING")
        fixture.access.notes = listOf(failed, active)
        fixture.access.local += listOf(failed.audioFile, active.audioFile)
        fixture.access.alreadyQueued += active.audioFile
        fixture.access.due[failed.audioFile] = 60_000L

        fixture.backlog.start()
        fixture.dispatcher.now = 250L
        fixture.dispatcher.runDueTimers()
        assertTrue(fixture.backlog.isBusy())
        fixture.backlog.requestScan(manual = true)
        fixture.backlog.requestScan(manual = true)
        fixture.dispatcher.drain()

        assertEquals(listOf(failed.audioFile to true), fixture.access.admitted)
        assertTrue(active.audioFile in fixture.access.alreadyQueued)
        assertEquals(1, fixture.access.enqueueCalls.count { it.first == failed.audioFile })
    }

    @Test
    fun stopFencesInFlightRestoreAndItsQueuedResultWithoutStoppingScribJobs() {
        val fixture = Fixture()
        val cloud = note("cloud", "PENDING")
        fixture.access.notes = listOf(cloud)
        fixture.access.cloud += cloud.audioFile
        fixture.access.onRestore = { fixture.backlog.stop() }

        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)
        fixture.backlog.awaitIdleIo()
        fixture.dispatcher.drain()

        assertEquals(listOf(cloud.audioFile), fixture.access.restored)
        assertTrue(fixture.access.admitted.isEmpty())
        assertTrue(fixture.access.listeners.isEmpty())
        assertFalse(fixture.backlog.isBusy())

        fixture.access.onRestore = {}
        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)
        assertEquals(listOf(cloud.audioFile to false), fixture.access.admitted)
    }

    @Test
    fun progressEventsAvoidMetadataScansButAnImmediateFailureAtEmptyQueueStillTriggersOne() {
        val fixture = Fixture()
        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)
        assertEquals(1, fixture.access.loads)

        repeat(20) { fixture.access.notifyStatus() }
        fixture.dispatcher.advanceBy(250L)
        assertEquals(1, fixture.access.loads)

        // Admission and terminal failure can both happen before the debounced listener.
        // The visible queue is empty both times, but its transition revision changed.
        fixture.access.queueRevision++
        fixture.access.notifyStatus()
        fixture.dispatcher.advanceBy(250L)
        assertEquals(2, fixture.access.loads)
    }

    @Test
    fun automaticDeadlineReadsForALargeBacklogStayOffMain() {
        val fixture = Fixture()
        fixture.access.notes = (1..100).map { note("failure-$it", "FAILED") }
        fixture.access.local += fixture.access.notes.map { it.audioFile }
        fixture.access.notes.forEach { fixture.access.due[it.audioFile] = 60_000L }

        fixture.backlog.start()
        fixture.dispatcher.advanceBy(250L)

        assertEquals(100, fixture.access.deadlineReads)
        assertTrue(fixture.access.everyDeadlineReadWasOnIo)
        assertTrue(fixture.access.admitted.isEmpty())
    }

    @Test
    fun singleNoteRestoreUsesTheBarrierAndFencesItsOldCallback() {
        val fixture = Fixture()
        val cloud = note("single", "FAILED")
        fixture.access.cloud += cloud.audioFile
        var callbacks = 0
        fixture.backlog.start()
        fixture.backlog.restoreForManualRetry(cloud.audioFile) { callbacks++ }
        fixture.backlog.stop()
        fixture.backlog.awaitIdleIo()
        fixture.dispatcher.drain()

        assertTrue(fixture.access.restored.isEmpty())
        assertEquals(0, callbacks)

        fixture.backlog.start()
        fixture.backlog.restoreForManualRetry(cloud.audioFile) { result ->
            assertTrue(result.isSuccess)
            assertFalse(fixture.dispatcher.inIo)
            callbacks++
        }
        fixture.backlog.awaitIdleIo()
        assertEquals(listOf(cloud.audioFile), fixture.access.restored)
        // The IO barrier does not wait for, or execute, a main-thread callback.
        assertEquals(0, callbacks)
        fixture.dispatcher.drain()
        assertEquals(1, callbacks)
        assertTrue(fixture.access.admitted.isEmpty())
    }

    @Test
    fun aGlobalSnapshotHoldStartingBeforeSingleNoteIoBlocksTheActualRestore() {
        val fixture = Fixture()
        val file = File("recordings/single.wav")
        var result: Result<Unit>? = null
        fixture.backlog.start()
        fixture.backlog.restoreForManualRetry(file) { result = it }
        fixture.access.cloudLocked = true

        fixture.backlog.awaitIdleIo()
        fixture.dispatcher.drain()

        assertTrue(fixture.access.restored.isEmpty())
        assertTrue(requireNotNull(result).isFailure)
    }

    private class Fixture {
        val dispatcher = FakeDispatcher()
        val access = FakeAccess(dispatcher)
        var writeLocked = false
        var callbacksWereOnMain = true
        var lockChecksWereOnMain = true
        val backlog = TranscriptionBacklog(access, dispatcher, {
            lockChecksWereOnMain = lockChecksWereOnMain && !dispatcher.inIo
            writeLocked
        }, {
            callbacksWereOnMain = callbacksWereOnMain && !dispatcher.inIo
        }, { dispatcher.now })
    }

    private class FakeAccess(private val dispatcher: FakeDispatcher) : TranscriptionBacklogAccess {
        var notes = emptyList<SavedVoiceNote>()
        val local = mutableSetOf<File>()
        val cloud = mutableSetOf<File>()
        var cloudLocked = false
        var enabled = true
        var automatic = true
        var restoreFails = false
        var onRestore: () -> Unit = {}
        var onRestoreFailure: (File, Boolean) -> Unit = { _, _ -> }
        val due = mutableMapOf<File, Long?>()
        val alreadyQueued = mutableSetOf<File>()
        val admitted = mutableListOf<Pair<File, Boolean>>()
        val enqueueCalls = mutableListOf<Pair<File, Boolean>>()
        val restored = mutableListOf<File>()
        val failedRestores = mutableListOf<Pair<File, Boolean>>()
        val listeners = mutableSetOf<() -> Unit>()
        var queueRevision = 0L
        var loads = 0
        var deadlineReads = 0
        var everyAdmissionWasOnMain = true
        var everyLoadWasOnIo = true
        var everyDeadlineReadWasOnIo = true

        override fun loadNotes(): List<SavedVoiceNote> {
            loads++
            everyLoadWasOnIo = everyLoadWasOnIo && dispatcher.inIo
            return notes
        }
        override fun cloudWriteLocked() = cloudLocked
        override fun isEnabled() = enabled
        override fun autoRetryEnabled() = automatic
        override fun nextAutomaticRetryAt(file: File): Long? {
            deadlineReads++
            everyDeadlineReadWasOnIo = everyDeadlineReadWasOnIo && dispatcher.inIo
            if (file in alreadyQueued) return null
            val note = notes.firstOrNull { it.audioFile == file } ?: return null
            if (!TranscriptionQueuePolicy.isAutomaticCandidate(note.transcriptionStatus, automatic, file in local)) return null
            return if (due.containsKey(file)) due[file] else 0L
        }
        override fun enqueueBatch(file: File, manual: Boolean): ScribTranscriber.BatchEnqueueResult {
            everyAdmissionWasOnMain = everyAdmissionWasOnMain && !dispatcher.inIo
            enqueueCalls += file to manual
            if (file in alreadyQueued) return ScribTranscriber.BatchEnqueueResult.ALREADY_QUEUED
            val note = notes.firstOrNull { it.audioFile == file }
            if (note == null || !TranscriptionQueuePolicy.isBatchCandidate(note.transcriptionStatus, manual)) {
                return ScribTranscriber.BatchEnqueueResult.NOT_ELIGIBLE
            }
            admitted += file to manual
            alreadyQueued += file
            return ScribTranscriber.BatchEnqueueResult.ADDED
        }
        override fun hasLocalAudio(file: File) = file in local
        override fun isCloudOnly(file: File) = file in cloud
        override fun restore(file: File) {
            restored += file
            if (restoreFails) error("Cloud unavailable")
            local += file
            cloud -= file
            onRestore()
        }
        override fun noteRestoreFailure(file: File, manual: Boolean) {
            failedRestores += file to manual
            onRestoreFailure(file, manual)
        }
        override fun clearRestoreFailures(file: File) = Unit
        override fun queueIdentity() = BacklogQueueIdentity(null, alreadyQueued.map(::recordingIdentity), queueRevision)
        override fun addStatusListener(listener: () -> Unit) { listeners += listener }
        override fun removeStatusListener(listener: () -> Unit) { listeners -= listener }
        fun notifyStatus() = listeners.toList().forEach { it() }
    }

    private class FakeDispatcher : TranscriptionBacklogDispatcher {
        private class Timer(val due: Long, val action: () -> Unit) { var cancelled = false }
        var now = 0L
        var inIo = false
        private val mainTasks = ArrayDeque<() -> Unit>()
        private val ioTasks = ArrayDeque<() -> Unit>()
        private val timers = mutableListOf<Timer>()

        override fun main(action: () -> Unit) {
            if (inIo) mainTasks.addLast(action) else action()
        }
        override fun io(action: () -> Unit) { ioTasks.addLast(action) }
        override fun schedule(delayMs: Long, action: () -> Unit): BacklogCancellation {
            val timer = Timer(now + delayMs, action)
            timers += timer
            return BacklogCancellation { timer.cancelled = true }
        }
        override fun awaitIdleIo() {
            while (ioTasks.isNotEmpty()) runIo()
        }
        fun advanceBy(milliseconds: Long) {
            now += milliseconds
            drain()
        }
        fun runDueTimers(): Boolean {
            val due = timers.filter { !it.cancelled && it.due <= now }.minByOrNull { it.due } ?: return false
            timers.remove(due)
            due.action()
            return true
        }
        fun drain() {
            repeat(1_000) {
                when {
                    mainTasks.isNotEmpty() -> mainTasks.removeFirst()()
                    runDueTimers() -> Unit
                    ioTasks.isNotEmpty() -> runIo()
                    else -> return
                }
            }
            error("Backlog did not become idle")
        }
        private fun runIo() {
            inIo = true
            try { ioTasks.removeFirst()() } finally { inIo = false }
        }
    }

    private fun note(id: String, status: String, textOnly: Boolean = false, topicOnly: Boolean = false) = SavedVoiceNote(
        audioFile = File("recordings/$id.wav"), recordedAtEpochMs = 1L, title = id,
        sourceApp = "Test", module = null, chapter = null, author = null,
        playbackPositionMs = null, sourceUrl = null, transcriptionStatus = status,
        transcript = null, transcriptSegments = emptyList(), textOnly = textOnly, topicOnly = topicOnly
    )
}
