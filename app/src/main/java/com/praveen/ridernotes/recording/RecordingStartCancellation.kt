package com.praveen.ridernotes.recording

/** Main-thread mailbox for an override Stop delivered before its matching service Start. */
internal class RecordingStartCancellation {
    data class Request(val lease: ControlLease, val forCall: Boolean)

    private var pending: Request? = null

    fun request(lease: ControlLease, forCall: Boolean) {
        pending = Request(lease, forCall || (pending?.lease == lease && pending?.forCall == true))
    }

    fun takeForStart(lease: ControlLease): Request? {
        val request = pending
        pending = null
        return request?.takeIf { it.lease == lease }
    }

    fun retainFor(currentLease: ControlLease?) {
        if (pending?.lease != currentLease) pending = null
    }
}
