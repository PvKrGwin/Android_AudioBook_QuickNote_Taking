package com.praveen.ridernotes.recording

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.AtomicFile
import com.praveen.ridernotes.media.MediaControlGateway
import com.praveen.ridernotes.voice.WakeListeningPreferences
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

internal data class WakeLogSettings(
    val enabled: Boolean = false,
    val audio: Boolean = false,
    val titles: Boolean = false,
    val notifications: Boolean = true
) {
    companion object {
        // Consent must never migrate from an Android backup to a different device.
        private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "wake-log-options.json"))

        @Synchronized fun read(context: Context): WakeLogSettings = runCatching {
            val value = JSONObject(file(context).readFully().toString(Charsets.UTF_8))
            WakeLogSettings(value.getBoolean("enabled"), value.getBoolean("audio"),
                value.getBoolean("titles"), value.optBoolean("notifications", true))
        }.getOrDefault(WakeLogSettings())

        @Synchronized fun write(context: Context, settings: WakeLogSettings) {
            val file = file(context)
            val bytes = JSONObject().put("enabled", settings.enabled)
                .put("audio", settings.enabled && settings.audio).put("titles", settings.enabled && settings.titles)
                .put("notifications", settings.notifications).toString().toByteArray()
            val out = file.startWrite()
            try {
                out.write(bytes)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
    }
}

internal object WakeLogQueue {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "RiderWakeLog").apply { isDaemon = true } }
    val dispatcher = worker.asCoroutineDispatcher()
    val revision = MutableStateFlow(0L)
    val warning = MutableStateFlow<String?>(null)
    val latest = MutableStateFlow<WakeEntry?>(null)
    fun files(context: Context) = WakeLogFiles(File(context.noBackupFilesDir, "wake-events-v1"))
    fun changed() { revision.value += 1 }
    fun rate(context: Context, id: String, change: (WakeReview) -> WakeReview) {
        files(context).rate(id, change)
        if (latest.value?.id == id) latest.value = null
        WakeReviewNotice.dismiss(context, id)
        changed()
    }
    fun submit(block: () -> Unit) {
        worker.execute {
            try { block() }
            catch (e: Exception) {
                warning.value = if (e.message == WakeLogFiles.FULL) WakeLogFiles.FULL
                    else "Wake log could not save an event. Check device storage."
            }
        }
    }
}

private val hardwareAddress = Regex("(?i)(?:[0-9a-f]{2}:){5}[0-9a-f]{2}")
private fun String.bounded(n: Int = 320): String = take(n + 17).replace(hardwareAddress, "[address]").take(n)

/** Only the first terminal outcome wins. Never borrow a global 'last command' from another turn. */
internal class WakeTrace(private val started: Long) {
    val fields = JSONObject()
    val transcripts = JSONArray()
    var outcome: String? = null
        private set
    var command: String? = null
        private set
    var durationMs = 0L
        private set

    @Synchronized fun add(vararg values: Pair<String, Any?>) {
        if (outcome != null) return
        for ((key, value) in values) {
            if (fields.length() >= 96 && !fields.has(key)) continue
            val safe = when (value) {
                null -> JSONObject.NULL
                is String -> value.bounded(640)
                is Boolean -> value
                is Number -> if (value.toDouble().isFinite()) value else JSONObject.NULL
                is Enum<*> -> value.name
                else -> JSONObject.NULL
            }
            fields.put(key, safe)
        }
    }

    @Synchronized fun transcript(engine: String, text: String?, decision: String?, now: Long) {
        if (outcome != null) return
        if (transcripts.length() >= 40) {
            fields.put("transcriptsTruncated", true)
            return
        }
        transcripts.put(JSONObject().put("engine", engine.take(48))
            .put("text", text?.bounded() ?: JSONObject.NULL)
            .put("decision", decision?.bounded() ?: JSONObject.NULL)
            .put("afterWakeMs", (now - started).coerceAtLeast(0L)))
    }

    @Synchronized fun finish(result: String, accepted: String?, now: Long): Boolean {
        if (outcome != null) return false
        outcome = result.take(64)
        command = accepted?.bounded(100)
        durationMs = (now - started).coerceAtLeast(0L)
        return true
    }
}

private fun WakeListeningPreferences.Options.asLog() = JSONObject()
    .put("echoCancelled", echoCancelled).put("highSensitivity", highSensitivity)
    .put("keywordThreshold", threshold.toDouble().let { kotlin.math.round(it * 100) / 100 })
    .put("filterSpeakerWakeLevel", filterSpeakerWakeLevel).put("minimumSpeakerWakeDbfs", minimumSpeakerWakeDbfs)
    .put("minimumCommandDbfs", minimumCommandDbfs).put("personalVoiceEnabled", personalVoiceEnabled)
    .put("personalVoiceThreshold", personalVoiceThreshold).put("savedWakesOnly", savedWakesOnly)
    .put("requiresEnrolledWake", requiresEnrolledWake).put("beamforming", beamforming)
    .put("googleCommands", googleCommands).put("lowerSpeakerForWake", lowerSpeakerForWake)
    .put("pauseForWeakBluetooth", pauseForWeakBluetooth).put("exitInPocket", exitInPocket)
    .put("pocketBluetoothMic", pocketBluetoothMic).put("pocketOnScreenOff", pocketOnScreenOff)

private fun phoneAtWake(context: Context, started: Long): JSONObject {
    val data = JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
        .put("androidApi", Build.VERSION.SDK_INT).put("androidRelease", Build.VERSION.RELEASE)
        .put("sampleDelayMs", SystemClock.elapsedRealtime() - started)
    runCatching {
        data.put("appVersion", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
        data.put("screenOn", context.getSystemService(PowerManager::class.java)?.isInteractive)
        data.put("locked", context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked)
        data.put("powerSave", context.getSystemService(PowerManager::class.java)?.isPowerSaveMode)
    }
    runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: return@runCatching
        data.put("audioMode", audio.mode).put("musicActiveAtSample", audio.isMusicActive)
            .put("mediaVolume", audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            .put("maxMediaVolume", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            .put("muted", audio.isStreamMute(AudioManager.STREAM_MUSIC))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            data.put("communicationType", audio.communicationDevice?.type)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val outputs = audio.getAudioDevicesForAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).build()).map { it.type }.distinct()
            data.put("outputTypes", JSONArray(outputs))
            data.put("observedOutput", when {
                outputs.isEmpty() -> "unknown"
                outputs.all { PhoneSpeakerRoute.speaker(it) } -> "phone_speaker"
                outputs.all { it in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID,
                    AudioDeviceInfo.TYPE_BLE_BROADCAST) } -> "bluetooth"
                else -> "other_or_mixed"
            })
        }
    }
    return data
}

private fun pcm(samples: FloatArray, limit: Int): ShortArray {
    val first = (samples.size - limit).coerceAtLeast(0)
    return ShortArray(samples.size - first) { i ->
        (samples[first + i].coerceIn(-1f, 1f) * 32768f).toInt().coerceIn(-32768, 32767).toShort()
    }
}

/** Per capture. No new microphone, route selection, audio focus, or recognition requests. */
internal class WakeLog(
    context: Context,
    private val options: WakeListeningPreferences.Options,
    private val inNote: Boolean,
    private val pocketBluetooth: Boolean
) {
    private val app = context.applicationContext
    private val consent = WakeLogSettings.read(app)
    val enabled = consent.enabled
    private val buffer = if (enabled && !inNote) WakeAudioBuffer() else null
    private val baseline by lazy {
        runCatching { WakeReference.snapshot(app) }.getOrNull()
    }

    fun observe(samples: ShortArray, count: Int) { buffer?.observe(samples, count) }
    fun resetAudio() { buffer?.reset() }

    fun begin(phrase: String, vararg fields: Pair<String, Any?>, wakeAudio: FloatArray? = null): Event? {
        if (!enabled) return null
        return runCatching {
            val started = SystemClock.elapsedRealtime()
            val voice = when {
                inNote -> null
                wakeAudio != null -> pcm(wakeAudio, 56_000)
                else -> buffer?.snapshot()
            }
            Event(phrase, started, System.currentTimeMillis(), voice).also { it.add(*fields) }
        }.getOrNull()
    }

    internal inner class Event(
        private val phrase: String, private val started: Long, private val utc: Long,
        private val wake: ShortArray?
    ) {
        private val trace = WakeTrace(started)
        private val session = HandsFreeSession.state.value
        private val note = if (inNote) MediaControlGateway.currentVoiceNoteContext() else null
        private var target: MediaControlGateway.VoicePlaybackTarget? = null
        private var commandSamples: ShortArray? = null
        private var phone = JSONObject()
        init {
            // Capture provider state before waiting on a command or doing model analysis.
            WakeLogQueue.submit { phone = phoneAtWake(app, started) }
        }

        @Synchronized fun media(target: MediaControlGateway.VoicePlaybackTarget?) {
            if (trace.outcome == null && this.target == null) this.target = target
        }
        fun add(vararg fields: Pair<String, Any?>) = trace.add(*fields)
        fun transcript(engine: String, text: String?, decision: String? = null) =
            trace.transcript(engine, text, decision, SystemClock.elapsedRealtime())

        @Synchronized fun commandAudio(samples: FloatArray) {
            if (inNote || trace.outcome != null || samples.isEmpty()) return
            commandSamples?.fill(0)
            commandSamples = pcm(samples, 48_000)
        }
        @Synchronized fun commandAudio(samples: ShortArray, count: Int = samples.size) {
            if (inNote || trace.outcome != null || count <= 0 || samples.isEmpty()) return
            commandSamples?.fill(0)
            commandSamples = samples.copyOf(minOf(count, samples.size, 48_000))
        }

        private fun mediaInfo(): JSONObject {
            val media = JSONObject()
            val selected = target
            if (selected is MediaControlGateway.VoicePlaybackTarget.Available) {
                media.put("playingAtWake", selected.wasPlaying).put("identified", selected.media.item != null)
                runCatching { media.put("package", MediaController(app, selected.media.session).packageName) }
                if (consent.titles) media.put("title", selected.media.item?.title?.bounded(120))
            } else if (selected is MediaControlGateway.VoicePlaybackTarget.Unavailable) {
                media.put("lookup", selected.result.status.name)
                if (trace.fields.optBoolean("speakerActive")) {
                    media.put("playingAtWake", true).put("evidence", "confirmed_speaker_playback")
                }
            }
            if (note != null) {
                media.put("linkedNote", !note.isStandalone).put("playingBeforeNote", note.wasPlaying)
                    .put("package", note.packageName)
                if (consent.titles) media.put("title", note.title?.bounded(120))
            }
            return media
        }

        @Synchronized fun finish(outcome: String, command: String? = null) {
            if (!trace.finish(outcome, command, SystemClock.elapsedRealtime())) return
            WakeLogQueue.submit {
                try { save() } finally { wake?.fill(0); commandSamples?.fill(0); commandSamples = null }
            }
        }

        private fun save() {
            val id = UUID.randomUUID().toString()
            val fields = trace.fields
            val output = when {
                pocketBluetooth -> "bluetooth"
                fields.optBoolean("speakerActive") || fields.optBoolean("phoneSpeakerSelected") -> "phone_speaker"
                fields.optString("output").isNotBlank() -> fields.optString("output")
                else -> phone.optString("observedOutput", "unknown")
            }
            val row = JSONObject().put("schema", WakeLogFiles.SCHEMA).put("id", id).put("timeUtcMs", utc)
                .put("sessionElapsedMs", (started - session.startedAtElapsedMs).coerceAtLeast(0L))
                .put("durationMs", trace.durationMs).put("phrase", phrase.bounded(96))
                .put("inNote", inNote).put("pocketBluetooth", pocketBluetooth).put("output", output)
                .put("media", mediaInfo()).put("phone", phone).put("settings", options.asLog())
                .put("fields", fields).put("transcripts", trace.transcripts).put("outcome", trace.outcome)
                .put("command", trace.command).put("audioOptIn", consent.audio && !inNote)
                .put("referenceAvailable", baseline != null)
            val clip = wake?.takeIf { it.isNotEmpty() }
            val action = commandSamples
            if (clip != null) row.put("wakeSignal", runCatching { WakeAudioAnalysis.measure(clip) }.getOrNull())
            else if (inNote) row.put("wakeSignal", JSONObject().put("noiseFloorDbfs", fields.opt("noiseFloorDbfs"))
                .put("sustainedWakeDbfs", fields.opt("wakeDbfs")))
            val ref = baseline
            val signal = row.optJSONObject("wakeSignal")
            if (signal != null && !signal.has("noiseFloorDbfs") && fields.optDouble("preWakeFloorDbfs").isFinite()) {
                signal.put("noiseFloorDbfs", fields.getDouble("preWakeFloorDbfs"))
                    .put("noiseSource", "preWakeFloorDbfs")
            }
            if (!inNote && ref != null && signal != null) {
                row.put("referenceComparison", runCatching {
                    WakeReference.compare(ref, fields.optString("wakeReferencePhrase", ""),
                        fields.optString("wakeInput", ""), signal)
                }.getOrNull())
            }
            if (action != null) row.put("commandSignal", runCatching { WakeAudioAnalysis.measureCommand(action) }.getOrNull())
            WakeLogQueue.files(app).save(row, baseline,
                if (consent.audio) clip?.let(WakeAudioAnalysis::wav) else null,
                if (consent.audio) action?.let(WakeAudioAnalysis::wav) else null)
            WakeLogQueue.latest.value = WakeEntry(row, WakeReview())
            WakeLogQueue.changed()
            if (consent.notifications) runCatching { WakeReviewNotice.post(app, id, utc, trace.command) }
        }
    }
}
