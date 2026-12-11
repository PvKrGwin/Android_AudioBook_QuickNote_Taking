package com.praveen.ridernotes.desktop

import java.util.EnumMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.prefs.Preferences
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent

/** Short interface sounds, independent of recording and note playback. */
internal object DesktopInteractionSounds {
    private const val PREFERENCE = "interfaceSounds"
    private val clickTimeout = TimeUnit.MILLISECONDS.toNanos(200)

    private enum class Cue(val asset: String) {
        CLICK("ui_tap_tick.wav"),
        DELETE("ui_delete_shatter.wav"),
        SYNC_COMPLETE("ui_sync_complete_chime.wav")
    }

    private val preferences = runCatching {
        Preferences.userRoot().node("com/praveen/ridernotes/desktop/appearance-m17")
    }.getOrNull()
    @Volatile private var enabledValue = runCatching { preferences?.getBoolean(PREFERENCE, true) ?: true }
        .getOrDefault(true)
    private val recordingRequests = AtomicInteger()
    private val generation = AtomicLong()
    private val active = EnumMap<Cue, Clip>(Cue::class.java)
    private val playback = ThreadPoolExecutor(
        1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(8),
        { task -> Thread(task, "rider-notes-interface-sounds").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    var enabled: Boolean
        get() = enabledValue
        set(value) {
            if (value == enabledValue) return
            enabledValue = value
            runCatching { preferences?.putBoolean(PREFERENCE, value) }
            if (!value) stopPlayback()
        }

    fun playClick() = play(Cue.CLICK)

    fun playDelete() = play(Cue.DELETE)

    fun playSyncComplete() = play(Cue.SYNC_COMPLETE)

    fun suspendForRecording(): AutoCloseable {
        recordingRequests.incrementAndGet()
        stopPlayback()
        val released = AtomicBoolean()
        return AutoCloseable {
            if (released.compareAndSet(false, true)) recordingRequests.decrementAndGet()
        }
    }

    private fun stopPlayback() {
        generation.incrementAndGet()
        runCatching {
            playback.execute {
                active.values.forEach { clip -> runCatching { clip.close() } }
                active.clear()
            }
        }
    }

    private fun canPlay(requestGeneration: Long): Boolean =
        enabledValue && recordingRequests.get() == 0 && generation.get() == requestGeneration

    private fun play(cue: Cue) {
        val requestGeneration = generation.get()
        if (!canPlay(requestGeneration)) return
        val requestedAt = System.nanoTime()
        runCatching {
            playback.execute {
                if (!canPlay(requestGeneration)) return@execute
                if (cue == Cue.CLICK && System.nanoTime() - requestedAt > clickTimeout) return@execute
                runCatching { playSample(cue, requestGeneration) }
            }
        }
    }

    private fun playSample(cue: Cue, requestGeneration: Long) {
        val audio = javaClass.getResource("/interaction-sounds/${cue.asset}") ?: return
        active.remove(cue)?.close()
        val clip = AudioSystem.getClip()
        try {
            AudioSystem.getAudioInputStream(audio).use { clip.open(it) }
            if (!canPlay(requestGeneration)) return
            clip.addLineListener { event ->
                if (event.type == LineEvent.Type.STOP) runCatching { clip.close() }
            }
            clip.start()
            if (canPlay(requestGeneration)) active[cue] = clip
        } finally {
            if (active[cue] !== clip) clip.close()
        }
    }
}
