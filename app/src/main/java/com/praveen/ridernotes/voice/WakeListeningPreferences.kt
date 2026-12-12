package com.praveen.ridernotes.voice

import android.content.Context

/** Settings are read at the beginning of each hands-free capture. */
internal object WakeListeningPreferences {
    data class Options(
        val echoCancelled: Boolean = true,
        val highSensitivity: Boolean = false
    ) {
        val threshold: Float get() = if (highSensitivity) 0.15f else 0.25f
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("rider_wake_listening", Context.MODE_PRIVATE)

    fun read(context: Context): Options = preferences(context).let {
        Options(it.getBoolean("echo_cancelled", true), it.getBoolean("high_sensitivity", false))
    }

    fun write(context: Context, options: Options) {
        preferences(context).edit()
            .putBoolean("echo_cancelled", options.echoCancelled)
            .putBoolean("high_sensitivity", options.highSensitivity)
            .apply()
    }
}
