package com.praveen.ridernotes.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.os.Build
import android.os.Handler
import android.os.SystemClock

/** Use the same evidence for the wake detector, temporary volume and accepted cue.
 * Multiple ports can drive a single phone. Keep the full port set for restoration. */
internal object PhoneSpeakerRoute {
    data class Port(val id: Int, val type: Int, val sink: Boolean)

    fun speaker(type: Int) = type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE

    /** Some phones briefly withdraw the selected media port on Pause. Treat
     * that gap as unknown. Do not send any command until selection returns. */
    fun missingSelection(manager: AudioManager): SpeakerMediaState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return SpeakerMediaState.ROUTE_CHANGED
        return runCatching {
            val communication = manager.communicationDevice?.type
            if (manager.mode == AudioManager.MODE_NORMAL &&
                (communication == null || communication == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE || speaker(communication)) &&
                manager.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()).isEmpty()) SpeakerMediaState.ROUTE_PENDING else SpeakerMediaState.ROUTE_CHANGED
        }.getOrDefault(SpeakerMediaState.ROUTE_CHANGED)
    }

    fun ids(
        selected: List<Port>,
        communicationType: Int?,
        systemRoutes: List<Int> = emptyList(),
        inventory: List<Port> = emptyList()
    ): Set<Int>? {
        if (communicationType != null && communicationType != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE &&
            !speaker(communicationType)) return null
        val outputs = selected.ifEmpty {
            // Inventory alone never proves selection. A second positive system
            // route is required and any connected external device vetoes it.
            if (systemRoutes.isEmpty() || systemRoutes.any { it != MediaRoute2Info.TYPE_BUILTIN_SPEAKER }) return null
            inventory.filter { it.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
        }
        if (outputs.isEmpty() || outputs.any { !it.sink || it.id <= 0 || !speaker(it.type) }) return null
        return outputs.mapTo(mutableSetOf()) { it.id }
    }

    fun selectedIds(context: Context, manager: AudioManager, media: List<AudioDeviceInfo>? = null): Set<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            if (manager.mode != AudioManager.MODE_NORMAL) return@runCatching null
            val selected = media ?: manager.getAudioDevicesForAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            fun port(device: AudioDeviceInfo) = Port(device.id, device.type, device.isSink)
            val communication = manager.communicationDevice?.type
            if (selected.isNotEmpty()) return@runCatching ids(selected.map(::port), communication)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return@runCatching null
            val routes = MediaRouter2.getInstance(context.applicationContext).systemController.selectedRoutes
            ids(emptyList(), communication, routes.map { it.type },
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map(::port))
        }.getOrNull()
    }
}

/** A single, non-renewable reduction. Only an unchanged speaker level belongs to us. */
internal class SpeakerWakeVolume {
    data class Output(val ids: Set<Int>, val level: Int, val minimum: Int, val maximum: Int)
    data class Change(val original: Output, val reduced: Output, val untilMs: Long)

    var pending: Change? = null
        private set

    fun begin(output: Output?, nowMs: Long): Change? {
        if (pending != null || output == null || output.ids.isEmpty() || output.ids.any { it <= 0 } ||
            output.minimum < 0 || output.level !in output.minimum..output.maximum) return null
        // Two steps on a 15-step phone. Limit the reduction at low volumes.
        val step = minOf((2 * (output.maximum - output.minimum) + 7) / 15,
            (output.level - output.minimum) / 4).coerceAtLeast(1)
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
internal class SpeakerWakePlayback(
    private val manager: AudioManager,
    private val main: Handler,
    private val context: Context
) {
    private val volume = SpeakerWakeVolume()
    private var timeout: Runnable? = null
    private var observedDip: WakeDipTracker.Ticket? = null
    @Volatile var detail = ""
        private set

    private fun speaker(): SpeakerWakeVolume.Output? = runCatching {
        val ids = PhoneSpeakerRoute.selectedIds(context, manager) ?: return@runCatching null
        if (manager.isVolumeFixed || manager.isStreamMute(AudioManager.STREAM_MUSIC)) return@runCatching null
        val min = manager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val level = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        // A headset may have connected during these calls. Never pair a stale
        // speaker ID with a level read from a different device.
        if (PhoneSpeakerRoute.selectedIds(context, manager) != ids) return@runCatching null
        SpeakerWakeVolume.Output(ids, level, min, max)
    }.getOrNull()

    fun lower(observer: WakeDipTracker? = null) {
        if (volume.pending != null) return
        detail = "Phone speaker · heard possible speech · playback inactive or call in progress"
        if (!runCatching {
                manager.mode == AudioManager.MODE_NORMAL && manager.isMusicActive
            }.getOrDefault(false)) return
        val output = speaker() ?: run {
            detail = "Phone speaker · output unconfirmed, muted or fixed"
            return
        }
        val change = volume.begin(output, SystemClock.elapsedRealtime()) ?: run {
            detail = "Phone speaker · volume already low (${output.level})"
            return
        }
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
            detail = "Phone speaker · route or volume changed before reduction"
            return
        }
        if (!setLevel(change.reduced.level)) {
            restore(change)
            detail = "Phone speaker · volume reduction failed"
            return
        }
        observedDip = observer?.begin(change.original.level, change.reduced.level, SystemClock.elapsedRealtime())
        detail = "Phone speaker · requested ${change.original.level} → ${change.reduced.level}"
        // A successful void setStreamVolume call need not change the volume.
        // Give Android a moment to publish the actual index, without extending the window.
        main.postDelayed({
            if (volume.pending === change) {
                val actual = speaker()
                observedDip?.verify(actual == change.reduced, SystemClock.elapsedRealtime())
                detail = when (actual) {
                    change.reduced -> "Phone speaker · checking for wake · ${change.original.level} → ${change.reduced.level} confirmed"
                    change.original -> "Phone speaker · Android reported no volume change"
                    else -> "Phone speaker · output or volume changed"
                }
            }
        }, 120L)
    }

    private fun setLevel(level: Int): Boolean = runCatching {
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
    }.isSuccess

    fun restore() {
        volume.pending?.let { restore(it) }
    }

    private fun restore(change: SpeakerWakeVolume.Change, expired: Boolean = false) {
        if (volume.pending !== change) return
        observedDip?.end()
        observedDip = null
        timeout?.let(main::removeCallbacks)
        timeout = null
        val current = speaker()
        val level = volume.finish(change, current)
        detail = when {
            current == change.original -> "Phone speaker · volume unchanged or already restored to ${change.original.level}"
            level == null -> "Phone speaker · output or volume changed · left untouched"
            !setLevel(level) -> "Phone speaker · could not restore volume"
            speaker() != change.original -> "Phone speaker · requested restoration to $level · unconfirmed"
            expired -> "Phone speaker · no wake in 2 s · restored ${change.reduced.level} → $level"
            else -> "Phone speaker · restored ${change.reduced.level} → $level"
        }
    }
}
