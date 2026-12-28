package com.praveen.ridernotes.recording

/** States refer only to the local session and item selected before the wake cue. */
internal enum class SpeakerMediaState { PAUSED, PLAYING, UNAVAILABLE, ROUTE_PENDING, ROUTE_CHANGED }

/** Main-thread timing for an accepted speaker wake or a linked phone note.
 * The first stage can fall back to audio focus. A note needs a stable player
 * pause and live microphone frames before it can announce its mode. */
internal class SpeakerMediaPause(private val startedMs: Long) {
    enum class Wake { WAIT, READY, FOCUS_ONLY, CANCEL }
    enum class Note { WAIT, ANNOUNCE, BEEP, FAILED }

    private var quietSince: Long? = null
    private var lastPauseAt: Long? = null
    private var announced = false
    private var announcementEnded: Long? = null
    private var beepStarted = false
    private var beepRetried = false

    var atCommand: SpeakerMediaState? = null
        private set
    var playingDuringCommand: Boolean? = null
        private set

    /** Only observations of the same selected item after the chime count.
     * A corrective pause must not erase a restart heard during the command. */
    fun commandObservation(state: SpeakerMediaState) {
        if (atCommand == null) atCommand = state
        if (state == SpeakerMediaState.PLAYING) playingDuringCommand = true
        else if (state == SpeakerMediaState.PAUSED && playingDuringCommand == null) playingDuringCommand = false
    }

    fun announcementFinished(now: Long) {
        if (announced && announcementEnded == null) announcementEnded = now
    }

    /** A player restarting during the beep invalidates that signal to speak.
     * Reconfirm quiet and issue a new beep once, never silently delay capture. */
    fun repeatBeep(now: Long): Boolean {
        if (!beepStarted || beepRetried) return false
        beepRetried = true
        beepStarted = false
        quietSince = null
        announcementEnded = now
        return true
    }

    fun mayRequestPause(now: Long): Boolean =
        lastPauseAt?.let { now - it >= 300L } ?: true

    fun observed(state: SpeakerMediaState, now: Long, requested: Boolean) {
        if (state == SpeakerMediaState.PLAYING && requested) lastPauseAt = now
        if (state == SpeakerMediaState.PAUSED) {
            if (quietSince == null) quietSince = now
        } else quietSince = null
    }

    fun stable(now: Long): Boolean = quietSince?.let { now - it >= 120L } == true

    fun wake(state: SpeakerMediaState, musicActive: Boolean, now: Long): Wake = when {
        state == SpeakerMediaState.ROUTE_CHANGED ||
            (state == SpeakerMediaState.ROUTE_PENDING && now - startedMs >= 1_000L) -> Wake.CANCEL
        state == SpeakerMediaState.PAUSED && stable(now) && !musicActive -> Wake.READY
        state == SpeakerMediaState.UNAVAILABLE && !musicActive -> Wake.READY
        now - startedMs >= 1_000L -> Wake.FOCUS_ONLY
        else -> Wake.WAIT
    }

    fun note(state: SpeakerMediaState, micReady: Boolean, now: Long): Note = when {
        state == SpeakerMediaState.ROUTE_CHANGED -> Note.FAILED
        beepStarted -> Note.WAIT
        announcementEnded != null && state == SpeakerMediaState.PAUSED && micReady && stable(now) -> {
            beepStarted = true
            Note.BEEP
        }
        announcementEnded?.let { now - it >= 3_000L } == true -> Note.FAILED
        announced -> Note.WAIT
        state == SpeakerMediaState.PAUSED && micReady && stable(now) -> {
            announced = true
            Note.ANNOUNCE
        }
        now - startedMs >= 3_000L -> Note.FAILED
        else -> Note.WAIT
    }
}
