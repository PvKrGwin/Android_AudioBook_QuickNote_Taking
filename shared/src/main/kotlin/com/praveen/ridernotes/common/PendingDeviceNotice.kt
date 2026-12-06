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
    val reportedAtEpochMs: Long
) {
    val fileName: String get() = "$PREFIX$deviceId.json"
    val displayName: String get() = "$deviceName (${if (deviceType == "WINDOWS_PC") "PC" else "Android"})"

    fun encode(): String = JSONObject()
        .put("schemaVersion", 1)
        .put("deviceId", deviceId)
        .put("deviceName", deviceName)
        .put("deviceType", deviceType)
        .put("pending", pending)
        .put("episodeId", episodeId)
        .put("reportedAtEpochMs", reportedAtEpochMs)
        .toString()

    companion object {
        const val PREFIX = "RiderNotes_Pending_Device_"
        const val MAX_BYTES = 4096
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
            val notice = PendingDeviceNotice(
                id, safeName(json.getString("deviceName")), type,
                json.getBoolean("pending"), episode, timestamp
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
