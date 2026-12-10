package com.praveen.ridernotes.common

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * Advisory-only sidecar. Never participates in backup data, delta reconciliation,
 * conflict detection, or any device's write gate.
 */
data class PendingDeviceNotice(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val pending: Boolean,
    val episodeId: String,
    val reportedAtEpochMs: Long,
    val state: String = if (pending) "PENDING" else "SYNCED"
) {
    val fileName: String get() = "$PREFIX$deviceId.json"
    val displayName: String get() = "$deviceName (${if (deviceType == "WINDOWS_PC") "PC" else "Android"})"

    fun isStale(now: Long = System.currentTimeMillis()): Boolean =
        now - reportedAtEpochMs >= STALE_AFTER_MS

    fun statusLabel(now: Long = System.currentTimeMillis()): String {
        val label = when (state) {
            "UPLOADING" -> "uploading changes"
            "MIRROR_PENDING" -> "Cloud 1 current; Cloud 2 pending"
            "STORAGE_FULL" -> "cloud storage full"
            "UPLOAD_FAILED" -> "upload needs retry"
            "SYNCED" -> "no local changes reported"
            "DETACHED" -> "cloud link removed"
            else -> "local changes pending"
        }
        return if (isStale(now)) "last reported: $label (device not recently confirmed)" else label
    }

    fun encode(): String = JSONObject()
        .put("schemaVersion", 1)
        .put("deviceId", deviceId)
        .put("deviceName", deviceName)
        .put("deviceType", deviceType)
        .put("pending", pending)
        .put("episodeId", episodeId)
        .put("reportedAtEpochMs", reportedAtEpochMs)
        .put("state", state)
        .toString()

    companion object {
        const val PREFIX = "RiderNotes_Pending_Device_"
        const val MAX_BYTES = 4096
        const val HEARTBEAT_MS = 30 * 60 * 1000L
        const val STALE_AFTER_MS = 24 * 60 * 60 * 1000L
        private val states = setOf("PENDING", "UPLOADING", "MIRROR_PENDING", "STORAGE_FULL",
            "UPLOAD_FAILED", "SYNCED", "DETACHED")
        private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val namePattern = Regex("${PREFIX}[0-9a-f-]{36}[.]json")

        fun isNoticeFile(name: String): Boolean =
            namePattern.matches(name) && uuid.matches(name.removePrefix(PREFIX).removeSuffix(".json"))

        fun readBounded(input: InputStream): String? {
            val buffer = ByteArray(1024)
            val output = ByteArrayOutputStream()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_BYTES) return null
                output.write(buffer, 0, count)
            }
            return output.toByteArray().toString(Charsets.UTF_8)
        }

        fun decode(text: String, expectedName: String? = null): PendingDeviceNotice? = runCatching {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            val json = JSONObject(text)
            require(json.getInt("schemaVersion") == 1)
            val id = json.getString("deviceId")
            val episode = json.getString("episodeId")
            val type = json.getString("deviceType")
            val timestamp = json.getLong("reportedAtEpochMs")
            require(uuid.matches(id) && uuid.matches(episode))
            require(type == "WINDOWS_PC" || type == "ANDROID")
            require(timestamp in 1 until Long.MAX_VALUE)
            require(json.get("pending") is Boolean)
            val pending = json.getBoolean("pending")
            val state = json.optString("state", if (pending) "PENDING" else "SYNCED")
                .takeIf { it in states && pending == isPendingState(it) }
                ?: if (pending) "PENDING" else "SYNCED"
            val notice = PendingDeviceNotice(
                id, safeName(json.getString("deviceName")), type,
                pending, episode, timestamp, state
            )
            require(expectedName == null || expectedName == notice.fileName)
            notice
        }.getOrNull()

        /** One stable episode per pending period; clean tombstones prevent stale notices reappearing. */
        fun transition(
            previous: PendingDeviceNotice?,
            deviceId: String,
            deviceName: String,
            deviceType: String,
            dirty: Boolean,
            now: Long = System.currentTimeMillis()
        ): PendingDeviceNotice? {
            require(uuid.matches(deviceId))
            require(deviceType == "WINDOWS_PC" || deviceType == "ANDROID")
            require(previous == null || previous.deviceId == deviceId)
            if (previous == null && !dirty) return null
            if (previous?.pending == dirty) return previous
            return PendingDeviceNotice(
                deviceId, safeName(deviceName), deviceType, dirty,
                if (dirty) UUID.randomUUID().toString() else requireNotNull(previous).episodeId,
                maxOf(now, (previous?.reportedAtEpochMs ?: 0L) + 1L)
            )
        }

        /** Retain last observed state if a provider temporarily omits or cannot read a sidecar. */
        fun mergeKnown(
            previous: List<PendingDeviceNotice>,
            incoming: List<PendingDeviceNotice>
        ): List<PendingDeviceNotice> {
            val latest = linkedMapOf<String, PendingDeviceNotice>()
            (previous + incoming).forEach { notice ->
                val old = latest[notice.deviceId]
                if (old == null || notice.reportedAtEpochMs > old.reportedAtEpochMs ||
                    (notice.reportedAtEpochMs == old.reportedAtEpochMs && old.pending && !notice.pending)) {
                    latest[notice.deviceId] = notice
                }
            }
            return latest.values.toList()
        }

        /**
         * A direct writer derives a single status from all configured destinations.
         * The exact same episode, timestamp and pending/cleared value go to every cloud.
         * A mirror is only allowed to relay notices from its designated primary source.
         */
        fun desiredOwnStatus(
            known: List<PendingDeviceNotice>,
            selfId: String,
            selfName: String,
            selfType: String,
            dirty: Boolean,
            now: Long = System.currentTimeMillis()
        ): PendingDeviceNotice? = transition(
            mergeKnown(emptyList(), known).firstOrNull { it.deviceId == selfId },
            selfId, selfName, selfType, dirty, now
        )

        fun isPendingState(state: String): Boolean = state != "SYNCED" && state != "DETACHED"

        /** A heartbeat refreshes last-reported time without generating another alert episode. */
        fun detailedStatus(
            known: List<PendingDeviceNotice>, selfId: String, selfName: String, selfType: String,
            state: String, now: Long = System.currentTimeMillis()
        ): PendingDeviceNotice? {
            require(state in states && state != "DETACHED")
            val old = mergeKnown(emptyList(), known).firstOrNull { it.deviceId == selfId }
            val pending = isPendingState(state)
            // Do not create a new marker just to advertise a never-dirty device.
            if (old == null && !pending) return null
            if (old != null && old.state == state && now - old.reportedAtEpochMs < HEARTBEAT_MS) return old
            val episode = if (old != null && old.state != "DETACHED" && (old.pending || !pending))
                old.episodeId else UUID.randomUUID().toString()
            return PendingDeviceNotice(selfId, safeName(selfName), selfType, pending, episode,
                maxOf(now, (old?.reportedAtEpochMs ?: 0L) + 1L), state)
        }

        /** Retiring a link is not a successful data sync, and applies to that folder only. */
        fun retire(old: PendingDeviceNotice, now: Long = System.currentTimeMillis()): PendingDeviceNotice =
            if (old.state == "DETACHED") old else old.copy(
                pending = false, state = "DETACHED",
                reportedAtEpochMs = maxOf(now, old.reportedAtEpochMs + 1L)
            )

        /** A retired link must not mask a live notice in a different configured cloud. */
        fun mergeDestinations(folders: List<List<PendingDeviceNotice>>): List<PendingDeviceNotice> {
            val all = folders.flatten()
            val active = mergeKnown(emptyList(), all.filter { it.state != "DETACHED" })
            val activeIds = active.map { it.deviceId }.toSet()
            return active + mergeKnown(emptyList(), all.filter {
                it.state == "DETACHED" && it.deviceId !in activeIds
            })
        }

        fun visibleOthers(known: List<PendingDeviceNotice>, selfId: String): List<PendingDeviceNotice> =
            known.filter { it.deviceId != selfId && it.state != "DETACHED" }
                .sortedWith(compareByDescending<PendingDeviceNotice> { it.pending }.thenBy { it.displayName.lowercase() })

        fun statusFor(
            localPending: Boolean, uploading: Boolean, storageFull: Boolean,
            mirrorPending: Boolean, uploadFailed: Boolean
        ): String = when {
            storageFull -> "STORAGE_FULL"
            uploading -> "UPLOADING"
            localPending && uploadFailed -> "UPLOAD_FAILED"
            localPending -> "PENDING"
            mirrorPending -> "MIRROR_PENDING"
            uploadFailed -> "UPLOAD_FAILED"
            else -> "SYNCED"
        }

        fun shouldWrite(existing: PendingDeviceNotice?, desired: PendingDeviceNotice): Boolean =
            existing == null || (existing != desired &&
                mergeKnown(listOf(existing), listOf(desired)).singleOrNull() == desired)

        fun secondaryTargets(
            primaryKnown: List<PendingDeviceNotice>,
            own: PendingDeviceNotice?,
            mirrorEnabled: Boolean,
            selfId: String
        ): List<PendingDeviceNotice> =
            (if (mirrorEnabled) primaryKnown.filter { it.deviceId != selfId } else emptyList()) +
                listOfNotNull(own)

        fun pendingOthers(known: List<PendingDeviceNotice>, selfId: String): List<PendingDeviceNotice> =
            known.filter { it.deviceId != selfId && it.pending }.sortedBy { it.displayName.lowercase() }

        fun newEpisodes(before: List<PendingDeviceNotice>, after: List<PendingDeviceNotice>): List<PendingDeviceNotice> {
            val seen = before.filter { it.pending }.map { it.deviceId to it.episodeId }.toSet()
            return after.filter { it.pending && (it.deviceId to it.episodeId) !in seen }
        }

        private fun safeName(value: String): String =
            value.filterNot { it.isISOControl() }.trim().take(100).ifBlank { "Other device" }
    }
}
