package com.praveen.ridernotes.recording

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper

/** One process-lifetime radio queue and one owner for diagnostic/production signal clients. */
internal object HeadsetBluetoothWorker {
    val handler: Handler by lazy {
        Handler(HandlerThread("HeadsetBluetoothSignal").apply { start() }.looper)
    }

    private var currentOwner: Any? = null
    private var currentProduction = false
    private var currentRelease: (() -> Unit)? = null

    /** All calls run on handler. A diagnostic may never displace production monitoring. */
    fun claim(owner: Any, production: Boolean, releasePrevious: () -> Unit): Boolean {
        checkWorker()
        if (currentOwner === owner) return true
        if (!production && currentOwner != null && currentProduction) return false
        val previous = currentRelease
        currentOwner = null
        currentProduction = false
        currentRelease = null
        // Clear ownership first: the old owner's cleanup may call release() recursively.
        if (runCatching { previous?.invoke() }.isFailure) return false
        if (currentOwner != null) return false
        currentOwner = owner
        currentProduction = production
        currentRelease = releasePrevious
        return true
    }

    fun release(owner: Any) {
        checkWorker()
        if (currentOwner !== owner) return
        currentOwner = null
        currentProduction = false
        currentRelease = null
    }

    private fun checkWorker() = check(Looper.myLooper() == handler.looper) {
        "Bluetooth signal ownership must run on its serial worker."
    }
}
