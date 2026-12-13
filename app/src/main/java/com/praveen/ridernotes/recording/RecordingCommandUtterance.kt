package com.praveen.ridernotes.recording

/**
 * A command is complete after 500 ms of quiet. The 3-second cap rejects an
 * utterance instead of turning a partial Back into the default 10-second action.
 * After rejection, drain the rest of that utterance before accepting new speech.
 */
internal class RecordingCommandUtterance {
    enum class Event { COMPLETE, TOO_LONG, RESET }

    private var sampleCount = 0L
    private var speechStart = -1L
    private var quietSamples = 0
    private var discarding = false

    val acceptsDecoderAudio: Boolean get() = !discarding

    fun accept(speech: Boolean, count: Int): Event? {
        if (count <= 0) return null
        sampleCount += count
        if (speech) {
            if (speechStart < 0L) speechStart = sampleCount - count
            quietSamples = 0
        } else if (speechStart >= 0L) quietSamples += count
        if (speechStart < 0L) return null
        if (discarding) {
            if (quietSamples < 8_000) return null
            reset()
            return Event.RESET
        }
        return when (commandUtteranceDecision(sampleCount - speechStart, quietSamples)) {
            CommandUtteranceDecision.Complete -> Event.COMPLETE
            CommandUtteranceDecision.TooLong -> {
                discarding = true
                Event.TOO_LONG
            }
            CommandUtteranceDecision.KeepListening -> null
        }
    }

    fun reset() {
        sampleCount = 0L
        speechStart = -1L
        quietSamples = 0
        discarding = false
    }
}
