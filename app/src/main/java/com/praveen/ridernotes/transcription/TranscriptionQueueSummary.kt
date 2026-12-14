package com.praveen.ridernotes.transcription

import com.praveen.ridernotes.recording.SavedVoiceNote
import java.io.File

/** Counts saved recordings, independently of whether Scrib is running in this process. */
data class TranscriptionQueueSummary(
    val failed: Int = 0,
    val pendingPc: Int = 0,
    val otherPending: Int = 0,
    val queued: Int = 0,
    val transcribing: Int = 0,
    val setupRequired: Int = 0,
    val noSpeech: Int = 0,
    val missingLocal: Int = 0
) {
    /** Queued/transcribing and missing-local counts are subsets, not additional recordings. */
    val unfinished: Int get() = failed + pendingPc + otherPending + setupRequired + noSpeech

    companion object {
        fun from(
            notes: Iterable<SavedVoiceNote>,
            hasLocalAudio: (File) -> Boolean = { it.isFile && it.length() > 0L }
        ): TranscriptionQueueSummary {
            var failed = 0
            var pendingPc = 0
            var otherPending = 0
            var queued = 0
            var transcribing = 0
            var setupRequired = 0
            var noSpeech = 0
            var missingLocal = 0
            notes.distinctBy { recordingIdentity(it.audioFile) }.filterNot { it.textOnly }.forEach { note ->
                val status = note.transcriptionStatus
                when {
                    TranscriptionQueuePolicy.isRecoverable(status) -> {
                        if (note.originDeviceType == "WINDOWS_PC") pendingPc++ else otherPending++
                        if (status == "QUEUED") queued++
                        if (status == "TRANSCRIBING") transcribing++
                    }
                    TranscriptionQueuePolicy.isFailed(status) -> failed++
                    TranscriptionQueuePolicy.needsSetup(status) -> setupRequired++
                    status == "NO_SPEECH" -> noSpeech++
                    else -> return@forEach
                }
                if (!hasLocalAudio(note.audioFile)) missingLocal++
            }
            return TranscriptionQueueSummary(
                failed, pendingPc, otherPending, queued, transcribing, setupRequired, noSpeech, missingLocal
            )
        }
    }
}

internal fun recordingIdentity(file: File): String = file.absoluteFile.normalize().path
