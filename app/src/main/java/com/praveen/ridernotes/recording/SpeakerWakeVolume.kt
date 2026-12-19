package com.praveen.ridernotes.recording

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock

/** A single, non-renewable reduction. Only an unchanged speaker level belongs to us. */
internal class SpeakerWakeVolume {
    data class Output(val id: Int, val level: Int, val minimum: Int, val maximum: Int)
    data class Change(val original: Output, val reduced: Output, val untilMs: Long)

    var pending: Change? = null
        private set

    fun begin(output: Output?, nowMs: Long): Change? {
        if (pending != null || output == null || output.id <= 0 ||
            output.minimum < 0 || output.level !in output.minimum..output.maximum) return null
        // One step on a 15-step phone. Scale proportionally on finer controls.
        val step = minOf((output.maximum - output.minimum + 7) / 15,
            (output.level - output.minimum) / 5).coerceAtLeast(1)
        val level = (output.level - step).coerceAtLeast(output.minimum + 1)
        if (level >= output.level) return null
        return Change(output, output.copy(level = level), nowMs + WINDOW_MS).also { pending = it }
    }

    fun finish(change: Change, current: Output?): Int? {
        if (pending !== change) return null
        pending = null
        return change.original.level.takeIf { current == change.reduced }
    }

    companion object {
        const val WINDOW_MS = 2_000L
    }
}

/** Main-thread owner. Never request focus during a speculative wake, since a
 * spoken-word player can pause on focus loss. No playback commands are sent. */
internal class SpeakerWakePlayback(private val manager: AudioManager, private val main: Handler) {
    private val volume = SpeakerWakeVolume()
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private var timeout: Runnable? = null
    @Volatile var detail = ""
        private set

    private fun selectedSpeakerId(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return manager.getAudioDevicesForAttributes(media).singleOrNull()?.takeIf {
            it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && it.isSink
        }?.id
    }

    private fun speaker(): SpeakerWakeVolume.Output? = runCatching {
        val id = selectedSpeakerId() ?: return@runCatching null
        if (manager.isVolumeFixed || manager.isStreamMute(AudioManager.STREAM_MUSIC)) return@runCatching null
        val min = manager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val level = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        // A headset may have connected during these calls. Never pair a stale
        // speaker ID with a level read from a different device.
        if (selectedSpeakerId() != id) return@runCatching null
        SpeakerWakeVolume.Output(id, level, min, max)
    }.getOrNull()

    fun lower() {
        if (volume.pending != null) return
        detail = "Phone speaker · heard possible speech · playback or volume not eligible"
        if (!runCatching {
                manager.mode == AudioManager.MODE_NORMAL && manager.isMusicActive
            }.getOrDefault(false)) return
        val change = volume.begin(speaker(), SystemClock.elapsedRealtime()) ?: return
        // Arm restoration first, even if a platform volume call fails midway.
        val expiry = Runnable { restore(change, expired = true) }
        timeout = expiry
        if (!main.postDelayed(expiry, (change.untilMs - SystemClock.elapsedRealtime()).coerceAtLeast(1L))) {
            volume.finish(change, null)
            timeout = null
            return
        }
        if (speaker() != change.original) {
            main.removeCallbacks(expiry)
            timeout = null
            volume.finish(change, null)
            return
        }
        if (!setLevel(change.reduced.level)) {
            restore(change)
            return
        }
        detail = "Phone speaker · checking for a wake phrase · ${change.original.level} → ${change.reduced.level}"
    }

    private fun setLevel(level: Int): Boolean = runCatching {
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
    }.isSuccess

    fun restore() {
        volume.pending?.let { restore(it) }
    }

    private fun restore(change: SpeakerWakeVolume.Change, expired: Boolean = false) {
        if (volume.pending !== change) return
        timeout?.let(main::removeCallbacks)
        timeout = null
        val level = volume.finish(change, speaker())
        detail = when {
            level == null -> "Phone speaker · output or volume changed · left untouched"
            setLevel(level) -> if (expired) "Phone speaker · no accepted wake in 2 s · restored volume to $level"
                else "Phone speaker · restored volume to $level"
            else -> "Phone speaker · could not restore volume"
        }
    }
}
