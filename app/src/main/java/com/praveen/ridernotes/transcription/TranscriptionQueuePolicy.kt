package com.praveen.ridernotes.transcription

/** Keep persisted note status separate from the process-local Scrib queue. */
internal object TranscriptionQueuePolicy {
    const val CONNECTION_TIMEOUT_MS = 30_000L
    const val MAX_CONNECTION_RETRIES = 1

    fun isRecoverable(status: String?): Boolean =
        status in setOf("PENDING", "QUEUED", "TRANSCRIBING")

    fun canResume(
        status: String?,
        textOnly: Boolean,
        localAudioBytes: Long,
        originDeviceType: String?,
        pcOnly: Boolean,
        cloudWriteLocked: Boolean
    ): Boolean =
        !cloudWriteLocked && !textOnly && localAudioBytes > 0L &&
            (!pcOnly || originDeviceType == "WINDOWS_PC") && isRecoverable(status)

    fun canRetryConnection(attempt: Int): Boolean = attempt < MAX_CONNECTION_RETRIES
}
