package com.praveen.ridernotes.transcription

import com.praveen.ridernotes.recording.SavedVoiceNote
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TranscriptionQueueSummaryTest {
    @Test
    fun keepsFailureSetupAndPendingOriginsSeparateWithProgressAsSubsets() {
        val notes = listOf(
            note("failed", "FAILED"),
            note("timeout", "TIMED_OUT", origin = "WINDOWS_PC"),
            note("pc-pending", "PENDING", origin = "WINDOWS_PC"),
            note("pc-queued", "QUEUED", origin = "WINDOWS_PC"),
            note("pc-active", "TRANSCRIBING", origin = "WINDOWS_PC"),
            note("phone-pending", "PENDING", origin = "ANDROID"),
            note("legacy-queued", "QUEUED"),
            note("phone-active", "TRANSCRIBING", origin = "ANDROID"),
            note("model", "MODEL_REQUIRED"),
            note("scrib", "SCRIB_NOT_ENABLED"),
            note("silent", "NO_SPEECH")
        )

        val summary = TranscriptionQueueSummary.from(notes) { true }

        assertEquals(TranscriptionQueueSummary(2, 3, 3, 2, 2, 2, 1, 0), summary)
        assertEquals(11, summary.unfinished)
    }

    @Test
    fun excludesTypedAndDeliberatelyStoppedOrUnrequestedRecordings() {
        val notes = listOf("PAUSED", "COMPLETED", "NOT_REQUESTED", "NOT_STARTED", "UNKNOWN")
            .map { note(it, it) } +
            note("typed", "PENDING", origin = "WINDOWS_PC", textOnly = true)

        assertEquals(TranscriptionQueueSummary(), TranscriptionQueueSummary.from(notes) { false })
    }

    @Test
    fun includesTopicOnlyAndCloudOnlyAudioOnceAcrossRepeatedPlacements() {
        val topic = note("topic", "FAILED", topicOnly = true)
        val pending = note("pc", "PENDING", origin = "WINDOWS_PC")
        val completedCloud = note("completed", "COMPLETED")

        val summary = TranscriptionQueueSummary.from(listOf(topic, pending, topic, completedCloud, pending)) {
            it.name == pending.audioFile.name
        }

        assertEquals(1, summary.failed)
        assertEquals(1, summary.pendingPc)
        assertEquals(1, summary.missingLocal)
        assertEquals(2, summary.unfinished)
    }

    @Test
    fun movesOnePcRecordingFromFailedThroughQueueToCompletionWithoutDoubleCounting() {
        val original = note("recording", "FAILED", origin = "WINDOWS_PC")
        val states = listOf("FAILED", "QUEUED", "TRANSCRIBING", "COMPLETED").map { status ->
            TranscriptionQueueSummary.from(listOf(original.copy(transcriptionStatus = status))) { true }
        }

        assertEquals(listOf(1, 0, 0, 0), states.map { it.failed })
        assertEquals(listOf(0, 1, 1, 0), states.map { it.pendingPc })
        assertEquals(listOf(0, 1, 0, 0), states.map { it.queued })
        assertEquals(listOf(0, 0, 1, 0), states.map { it.transcribing })
        assertEquals(listOf(1, 1, 1, 0), states.map { it.unfinished })
    }

    private fun note(
        id: String,
        status: String,
        origin: String? = null,
        textOnly: Boolean = false,
        topicOnly: Boolean = false
    ) = SavedVoiceNote(
        audioFile = File("recordings/$id.wav"), recordedAtEpochMs = 1L, title = id,
        sourceApp = "Test", module = null, chapter = null, author = null,
        playbackPositionMs = null, sourceUrl = null, transcriptionStatus = status,
        transcript = null, transcriptSegments = emptyList(), textOnly = textOnly,
        topicOnly = topicOnly, originDeviceType = origin
    )
}
