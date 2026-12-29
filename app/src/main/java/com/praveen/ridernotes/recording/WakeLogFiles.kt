package com.praveen.ridernotes.recording

import com.praveen.ridernotes.voice.VoiceWakeAddress
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class WakeLabel { PENDING, TP, FP, FN }
internal enum class WakeEnvironment(val title: String) {
    UNKNOWN("Unspecified"), QUIET("Quiet"), NOISY("Noisy"), CAR("Car / road"),
    NAVIGATION("Navigation"), MEDIA("Media voices"), PEOPLE("Other speakers"), OTHER("Other")
}
internal enum class CommandReview(val title: String) {
    UNKNOWN("Unrated"), CORRECT("Correct"), WRONG("Wrong action"), MISSED("Missed"),
    UNINTENDED("Unintended action"), NONE("No command intended")
}

/** Manual mouth-to-phone estimate at wake time, independent of the microphone route. */
internal enum class WakeDistance(val title: String) {
    UNKNOWN("Unknown"), UNDER_20("Under 20 cm"), CM_20_49("20–49 cm"), CM_50_99("50–99 cm"),
    CM_100_199("100–199 cm"), CM_200_299("200–299 cm"), CM_300_PLUS("300 cm or more"),
    IN_POCKET("In pocket");

    companion object {
        fun read(code: String): WakeDistance = entries.firstOrNull { it.name == code } ?: UNKNOWN
    }
}

internal data class WakeReview(
    val label: WakeLabel = WakeLabel.PENDING,
    val environment: WakeEnvironment = WakeEnvironment.UNKNOWN,
    val command: CommandReview = CommandReview.UNKNOWN,
    val expected: String = "",
    val intendedPhrase: String = "",
    val distance: WakeDistance = WakeDistance.UNKNOWN
) {
    fun json() = JSONObject().put("label", label.name).put("environment", environment.name)
        .put("command", command.name).put("expected", expected.trim().take(180))
        .put("intendedPhrase", intendedPhrase).put("distanceRangeCm", distance.name)

    companion object {
        fun read(value: JSONObject?) = if (value == null) WakeReview() else WakeReview(
            WakeLabel.valueOf(value.getString("label")),
            WakeEnvironment.valueOf(value.getString("environment")),
            CommandReview.valueOf(value.getString("command")),
            value.optString("expected", ""),
            value.optString("intendedPhrase", ""),
            WakeDistance.read(value.optString("distanceRangeCm", ""))
        )
    }
}

internal data class WakeEntry(val data: JSONObject, val review: WakeReview) {
    val id: String get() = data.getString("id")
    val time: Long get() = data.getLong("timeUtcMs")
    val phrase: String get() = data.getString("phrase")
    val outcome: String get() = data.optString("outcome", "interrupted")
    val command: String get() = data.optString("command", "")
    val clips: Boolean get() = data.optBoolean("wakeClip") || data.optBoolean("commandClip")
    val output: String get() = data.optString("output", "unknown")
    val media: String get() = data.optJSONObject("media")?.let {
        if (it.has("playingAtWake") && !it.isNull("playingAtWake")) {
            if (it.getBoolean("playingAtWake")) "playing" else "paused"
        } else "unknown"
    } ?: "unknown"
}

/** Private to wake diagnostics. Callers serialize all reads/writes on one worker.
 * No cloud journal, note store, user filenames, external paths or sync callbacks. */
internal class WakeLogFiles(private val root: File) {
    private val events get() = File(root, "events")
    private val references get() = File(root, "references")
    private fun eventFolder(id: String): File {
        require(validId(id))
        return File(events, id)
    }
    fun clip(id: String, wake: Boolean): File =
        File(eventFolder(id), if (wake) "wake.wav" else "command.wav")
    private fun reference(id: String): File {
        require(id.matches(Regex("[0-9a-f]{24}")))
        return File(references, "$id.json")
    }
    private fun folders(): List<File> = if (!events.exists()) emptyList() else
        checkNotNull(events.listFiles()).filter { it.isDirectory && validId(it.name) }

    /** Match the exact set shown at confirmation. A stale or empty selection
     * must never turn into a partial operation or a request for all events. */
    private fun selected(available: List<File>, ids: Set<String>): List<File> {
        val requested = ids.toSet()
        require(requested.isNotEmpty() && requested.all { validId(it) })
        val matches = available.filter { it.name in requested }
        require(matches.size == requested.size) { "Some selected events are no longer available." }
        return matches
    }

    fun entries(): List<WakeEntry> = entries(folders(), includeEnrollment = true)

    /** Restore the Home prompt after leaving listening or restarting. Never load audio or profiles here. */
    fun newestUntitledMiss(): WakeEntry? = folders().asSequence().mapNotNull { folder ->
        val review = review(folder)
        if (review.label != WakeLabel.FN || review.intendedPhrase.isNotBlank()) return@mapNotNull null
        val data = readEvent(folder)
        if (data.optString("outcome") != MISSED) return@mapNotNull null
        WakeEntry(data, review)
    }.maxByOrNull { it.time }

    private fun entries(folders: List<File>, includeEnrollment: Boolean): List<WakeEntry> {
        val profiles = if (includeEnrollment) mutableMapOf<String, JSONObject>() else null
        return folders.map { folder -> entry(folder, profiles) }.sortedByDescending { it.time }
    }

    private fun readEvent(folder: File): JSONObject {
        val data = JSONObject(File(folder, "event.json").readText())
        check(data.getString("id") == folder.name)
        return data
    }

    private fun entry(folder: File, profiles: MutableMap<String, JSONObject>?): WakeEntry {
        val data = readEvent(folder)
        if (profiles == null) omitEnrollment(data)
        val review = review(folder)
        check((review.label == WakeLabel.FN) == (data.optString("outcome") == MISSED))
        if (review.label == WakeLabel.FN && review.intendedPhrase.isNotEmpty()) {
            // Resolve the current review against the immutable enrollment at capture.
            // Never compare a new label using an older label's measurements.
            data.put("phrase", review.intendedPhrase)
            val id = data.optString("referenceId", "")
            val comparison = data.optJSONObject("wakeComparison")
            val localized = comparison?.takeIf { it.optString("phrase") == review.intendedPhrase }
                ?.optJSONObject("localizedSignal")
            val signal = localized ?: data.optJSONObject("wakeSignal")
            if (profiles != null && id.isNotEmpty() && signal != null) {
                val profile = profiles.getOrPut(id) { JSONObject(reference(id).readText()) }
                val input = data.optJSONObject("fields")?.optString("wakeInput", "").orEmpty()
                data.put("referenceComparison", WakeReference.compare(profile, review.intendedPhrase, input, signal)
                    .put("phraseSource", "manual_review").put("regionSource", signal.optString("regionSource", "unknown")))
            }
        }
        return WakeEntry(data, review)
    }

    /** This object was freshly read for this one export. Some recognizer
     * explanations contain a speaker score even in the transcript rows. */
    private fun omitEnrollment(data: JSONObject) {
        data.remove("referenceId")
        data.remove("referenceAvailable")
        data.remove("referenceComparison")
        // The entire comparison includes results derived from private enrollment.
        data.remove("wakeComparison")
        data.optJSONObject("fields")?.apply {
            remove("wakeReferencePhrase")
            remove("wakeVoiceCheck")
            remove("commandDecision")
            remove("recentRejection")
        }
        data.optJSONArray("transcripts")?.let { lines ->
            for (i in 0 until lines.length()) lines.optJSONObject(i)?.remove("decision")
        }
    }

    private fun review(folder: File): WakeReview {
        val file = File(folder, "review.json")
        return WakeReview.read(if (file.isFile) JSONObject(file.readText()) else null)
    }

    private fun write(file: File, bytes: ByteArray) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val stage = File(file.parentFile, "." + file.name + ".tmp")
        try {
            stage.writeBytes(bytes)
            Files.move(stage.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { stage.delete() }
    }

    // Keep only the last explicit choice here, separate from the event records.
    // Reading or exporting a review must never apply a different event's distance.
    private val distanceChoice get() = File(root, "last-distance.txt")
    fun lastDistance(): WakeDistance = runCatching {
        if (distanceChoice.isFile) WakeDistance.read(distanceChoice.readText()) else WakeDistance.UNKNOWN
    }.getOrDefault(WakeDistance.UNKNOWN)

    fun rate(id: String, rememberDistance: Boolean = false, change: (WakeReview) -> WakeReview): WakeReview? {
        val folder = eventFolder(id)
        if (!File(folder, "event.json").isFile) return null
        val previous = review(folder)
        val next = change(previous)
        if ((previous.label == WakeLabel.FN) != (next.label == WakeLabel.FN)) return null
        if (next.label == WakeLabel.FN && next.command != CommandReview.UNKNOWN) return null
        if (next.intendedPhrase.isNotEmpty() && (next.label != WakeLabel.FN ||
                VoiceWakeAddress.entries.none { it.displayName == next.intendedPhrase })) return null
        write(File(folder, "review.json"), next.json().toString().toByteArray())
        if (rememberDistance) write(distanceChoice, next.distance.name.toByteArray())
        return next
    }

    fun save(data: JSONObject, baseline: JSONObject?, wake: ByteArray?, command: ByteArray?) {
        val folder = eventFolder(data.getString("id"))
        check(!folder.exists())
        val inNote = data.getBoolean("inNote")
        check(!inNote || (wake == null && command == null))
        check((wake == null && command == null) || data.getBoolean("audioOptIn"))
        val missed = data.optString("outcome") == MISSED
        check(missed == (data.optJSONObject("fields")?.optString("wakeEngine") == "manual_fn"))
        val initialReview = if (missed) {
            check(!inNote && wake != null && wake.isNotEmpty() && command == null && data.isNull("command"))
            WakeReview(label = WakeLabel.FN).json().toString().toByteArray()
        } else null
        check(!data.has("referenceId"))
        check(events.isDirectory || events.mkdirs())
        // A killed process may leave a hidden staging directory. Never export it.
        events.listFiles()?.filter { it.name.startsWith(".pending-") }?.forEach { it.deleteRecursively() }
        val ref = baseline?.let { reference(it.getString("referenceId")) }
        val newReference = if (ref != null && !ref.isFile) baseline.toString().toByteArray() else null
        if (ref != null) data.put("referenceId", ref.nameWithoutExtension)
        data.put("wakeClip", wake != null).put("commandClip", command != null)
        val json = data.toString().toByteArray()
        val size = listOfNotNull(newReference, wake, command, json, initialReview).sumOf { it.size.toLong() }
        check(folders().size < MAX_EVENTS && root.walkTopDown().filter { it.isFile }.sumOf { it.length() } + size <= MAX_BYTES &&
            root.usableSpace > RESERVED_BYTES + size) { FULL }
        val stage = File(events, ".pending-" + folder.name)
        check(stage.mkdir())
        try {
            if (newReference != null) write(checkNotNull(ref), newReference)
            File(stage, "event.json").writeBytes(json)
            if (initialReview != null) File(stage, "review.json").writeBytes(initialReview)
            if (wake != null) File(stage, "wake.wav").writeBytes(wake)
            if (command != null) File(stage, "command.wav").writeBytes(command)
            check(stage.renameTo(folder))
        } catch (error: Exception) {
            if (newReference != null) ref?.delete()
            throw error
        } finally { if (stage.exists()) stage.deleteRecursively() }
    }

    fun delete(id: String) {
        if (eventFolder(id).exists()) deleteSelected(setOf(id))
    }

    fun deleteSelected(selectedIds: Set<String>): Int {
        val available = folders()
        val removing = selected(available, selectedIds)
        // Validate every event and resolve shared references before removing
        // anything. Read each header once even when selecting every page.
        val refs = available.associateWith { folder ->
            readEvent(folder).optString("referenceId", "").takeIf { it.isNotBlank() }?.let(::reference)
        }
        val retained = (refs.keys - removing.toSet()).mapNotNull { refs[it] }.toSet()
        val unused = removing.mapNotNull { refs[it] }.toSet() - retained
        for (folder in removing) check(folder.deleteRecursively())
        for (file in unused) check(!file.exists() || file.delete())
        return removing.size
    }

    fun clear() { check(root.deleteRecursively()) }

    fun export(
        stream: OutputStream, includeClips: Boolean,
        selectedIds: Set<String>? = null, includeEnrollment: Boolean = true
    ): Int {
        val available = folders()
        val all = entries(if (selectedIds == null) available else selected(available, selectedIds), includeEnrollment)
        require(all.isNotEmpty())
        val ids = all.mapNotNull { it.data.optString("referenceId").takeIf(String::isNotEmpty) }.distinct()
        ZipOutputStream(stream.buffered()).use { zip ->
            fun put(name: String, body: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                body()
                zip.closeEntry()
            }
            fun json(name: String, value: JSONObject) = put(name) { zip.write(value.toString(2).toByteArray()) }
            val index = JSONArray()
            for (event in all) {
                val path = "events/" + event.id + "/"
                val item = event.data.put("review", event.review.json())
                for (part in listOf("wake", "command")) {
                    val key = part + "Clip"
                    val present = includeClips && item.optBoolean(key) && !item.getBoolean("inNote") &&
                        item.getBoolean("audioOptIn") && (part == "wake" || event.review.label != WakeLabel.FN)
                    item.put(key, present)
                    if (present) put(path + part + ".wav") {
                        File(eventFolder(event.id), part + ".wav").inputStream().use { it.copyTo(zip) }
                    }
                }
                json(path + "event.json", item)
                index.put(JSONObject().put("id", event.id).put("timeUtcMs", event.time).put("output", event.output)
                    .put("phrase", event.phrase).put("outcome", event.outcome).put("command", event.command)
                    .put("media", event.media).put("label", event.review.label.name)
                    .put("environment", event.review.environment.name)
                    .put("distanceRangeCm", event.review.distance.name).put("path", path + "event.json"))
            }
            for (id in ids) put("references/" + id + ".json") {
                reference(id).inputStream().use { it.copyTo(zip) }
            }
            json("manifest.json", JSONObject().put("schema", SCHEMA).put("exportedUtcMs", System.currentTimeMillis())
                .put("eventCount", all.size).put("clipsRequested", includeClips).put("referenceIds", JSONArray(ids))
                .put("enrollmentRequested", includeEnrollment)
                .put("fnCount", all.count { it.review.label == WakeLabel.FN })
                .put("events", index))
            json("comparison.json", compare(all, includeEnrollment))
            put("README.txt") { zip.write(GUIDE.toByteArray()) }
        }
        return all.size
    }

    companion object {
        const val SCHEMA = "rider-wake-log/1"
        const val MISSED = "missed_wake"
        const val MAX_EVENTS = 500
        const val MAX_BYTES = 96L * 1024 * 1024
        const val RESERVED_BYTES = 64L * 1024 * 1024
        const val FULL = "Wake log full or storage low. Export and clear local events to keep logging."
        fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

        private const val GUIDE = """Rider Notes hands-free event log
Private. Share only after reviewing transcripts, media details and any optional WAVs.
manifest.json lists each event and relative path. One id identifies one wake, including any Back follow-up.
review.label is the user's rating of the wake itself. TP = intentional, FP = unintended, PENDING = unreviewed.
FN = manually reported missed wake. timeUtcMs and playback refer to the mark. The phrase time is unknown.
review.intendedPhrase is the user's selection. A blank means unknown. A level rise is only an estimate.
An FN wake.wav contains up to 5 seconds of idle mic audio ending near the mark. It may include other voices.
review.command rates the resulting action separately. A timeout does not imply a false wake.
review.distanceRangeCm is a manual estimate from mouth to phone at wake time, regardless of mic.
Values are UNDER_20, CM_20_49, CM_50_99, CM_100_199, CM_200_299, CM_300_PLUS, IN_POCKET or UNKNOWN.
IN_POCKET describes placement. UNKNOWN includes older reviews with no distance.
timeUtcMs is Unix time in milliseconds. Transcript times are relative to acceptance. Missing values are unknown.
Only engines that actually ran can report results. The optional comparison uses its own local models.
When requested, referenceId links to the enrolled phrase summaries in references/. No saved voice templates are included.
M17.4 wakeComparison runs only on confirmed phone mic audio in current builds. It cannot wake the app or run a command.
Window offsets are samples at 16 kHz. First and last token positions are approximate.
Build 9 windows are a mono replay. Motion, split and retry offsets are relative to that window.
firstTokenSample and lastTokenSample on replay rows are absolute offsets into the saved clip.
recentPhoneWindows are separate live observations up to five seconds before the mark.
They may describe other sounds. Their dip estimates, beam lags and scores never enter the mono replay.
A level change is a volume index. Only dipDropDb and dipAttenuationDb measure decibels per band.
A confirmed comparison is an experimental match, not a notification, recognition probability or wake.
comparison.json separates reviewed labels and counts replay decisions. Check the phrase as well as the decision.
For a missed wake, wakeClipPeak20Dbfs covers the whole clip and can include louder sounds after the phrase.
The ordinary wakeSignal is unchanged. For a manually labelled FN with one matching localized phrase,
referenceComparison uses that interval and reports regionSource=comparison_keyword_tokens.
The optional comparison is omitted unless enrollment statistics are included.
Without enrollment, the export omits profile comparisons and decision details that can contain speaker scores.
Acoustic levels are mixed microphone dBFS. The wake noise floor uses the 20th percentile of an earlier
background segment where available. Overlapping speech, gain and playback can bias the SNR estimate.
Optional WAVs are mono 16 kHz PCM. A wake clip can include preceding sounds. No note recordings are included.
comparison.json groups detections by route, playback, environment, distance, personal mode, phrase and reference.
Counts and comparisons cover only the exported events. Filtering on labels can bias precision and recall.
Compare reviewed labels under similar conditions. Unreviewed events are excluded from precision.
reportedRecall is TP/(TP+FN). Incomplete manual reports and pending reviews can bias it.
Elapsed listening time is needed to measure false alarms per hour. No setting is auto-tuned.
"""
        fun compare(all: List<WakeEntry>, includeEnrollment: Boolean = true): JSONObject {
            val groups = all.groupBy {
                listOf(it.output, it.media, it.review.environment.name, it.phrase,
                    it.data.optJSONObject("settings")?.optBoolean("personalVoiceEnabled")?.toString() ?: "unknown",
                    if (includeEnrollment) it.data.optString("referenceId", "unavailable") else "unavailable",
                    it.data.optBoolean("inNote").toString(),
                    it.data.optJSONObject("fields")?.optString("wakeInput", "unknown") ?: "unknown",
                    it.review.distance.name)
            }
            val result = JSONArray()
            for ((key, group) in groups) {
                val tp = group.count { it.review.label == WakeLabel.TP }
                val fp = group.count { it.review.label == WakeLabel.FP }
                val fn = group.count { it.review.label == WakeLabel.FN }
                val stats = JSONObject().put("output", key[0]).put("media", key[1]).put("environment", key[2])
                    .put("phrase", key[3]).put("personalVoice", key[4])
                    .put("inNote", key[6].toBoolean()).put("wakeInput", key[7])
                    .put("distanceRangeCm", key[8])
                    .put("tp", tp).put("fp", fp).put("fn", fn).put("pending", group.size - tp - fp - fn)
                    .put("reviewedPrecision", if (tp + fp == 0) JSONObject.NULL else tp.toDouble() / (tp + fp))
                    .put("reportedRecall", if (tp + fn == 0) JSONObject.NULL else tp.toDouble() / (tp + fn))
                if (includeEnrollment) stats.put("referenceId", key[5])
                for (label in listOf(WakeLabel.TP, WakeLabel.FP, WakeLabel.FN)) {
                    val rows = group.filter { it.review.label == label }
                    val details = JSONObject().put("outcomes", JSONObject(rows.groupingBy { it.outcome }.eachCount()))
                    if (includeEnrollment) {
                        val reports = rows.mapNotNull { it.data.optJSONObject("wakeComparison") }
                        if (reports.isNotEmpty()) {
                            val decisions = reports.groupingBy { it.optString("decision", "unknown") }.eachCount()
                            details.put("phoneComparison", JSONObject().put("events", reports.size)
                                .put("decisions", JSONObject(decisions))
                                .put("confirmedPhrases", JSONObject(reports.filter { it.optString("decision") == "confirmed" }
                                    .groupingBy { it.optString("phrase", "unknown") }.eachCount())))
                        }
                    }
                    if (label != WakeLabel.FN)
                        details.put("commandReview", JSONObject(rows.groupingBy { it.review.command.name }.eachCount()))
                    for (field in listOf("noiseFloorDbfs", "signalDbfs", "snrEstimateDb", "rmsDbfs")) {
                        val values = rows.mapNotNull { it.data.optJSONObject("wakeSignal")?.optDouble(field)?.takeIf(Double::isFinite) }.sorted()
                        if (values.isNotEmpty()) details.put(field, JSONObject().put("n", values.size)
                            .put("median", (values[values.lastIndex / 2] + values[values.size / 2]) / 2))
                    }
                    stats.put(label.name, details)
                }
                result.put(stats)
            }
            return JSONObject().put("groups", result)
        }
    }
}
