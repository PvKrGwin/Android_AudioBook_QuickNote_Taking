package com.praveen.ridernotes.desktop

import java.net.InetAddress
import java.util.UUID
import java.util.prefs.Preferences

enum class DesktopDestinationSyncState {
    NOT_CONFIGURED,
    PENDING,
    SYNCING,
    COMPLETED,
    FAILED,
    STORAGE_FULL;

    val failed: Boolean get() = this == FAILED || this == STORAGE_FULL
}

data class DesktopDestinationStatus(
    val state: DesktopDestinationSyncState,
    val message: String,
    val updatedAtEpochMs: Long? = null
)

object DesktopDeviceIdentity {
    private val preferences = Preferences.userRoot().node("com/praveen/ridernotes/desktop")

    fun id(): String {
        val existing = preferences.get(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        return UUID.randomUUID().toString().also {
            preferences.put(KEY_DEVICE_ID, it)
            preferences.flush()
        }
    }

    fun name(): String = preferences.get(KEY_DEVICE_NAME, null)
        ?.takeIf(String::isNotBlank)
        ?: runCatching { InetAddress.getLocalHost().hostName }
            .getOrNull()
            ?.takeIf(String::isNotBlank)
        ?: "Windows PC"

    fun lastBackupPath(): String? = preferences.get(KEY_BACKUP_PATH, null)

    fun rememberBackupPath(path: String) {
        preferences.put(KEY_BACKUP_PATH, path)
        preferences.flush()
    }

    fun secondaryBackupPath(): String? = preferences.get(KEY_SECONDARY_BACKUP_PATH, null)

    fun rememberSecondaryBackupPath(path: String?) {
        if (path.isNullOrBlank()) {
            preferences.remove(KEY_SECONDARY_BACKUP_PATH)
        } else {
            preferences.put(KEY_SECONDARY_BACKUP_PATH, path)
        }
        preferences.flush()
    }

    fun automaticCloud2MirrorEnabled(): Boolean =
        preferences.getBoolean(KEY_AUTOMATIC_CLOUD_2_MIRROR, true)

    fun rememberAutomaticCloud2MirrorEnabled(enabled: Boolean) {
        preferences.putBoolean(KEY_AUTOMATIC_CLOUD_2_MIRROR, enabled)
        preferences.flush()
    }

    fun primaryCloudStatus(): DesktopDestinationStatus = cloudStatus(PRIMARY)

    fun secondaryCloudStatus(): DesktopDestinationStatus =
        if (secondaryBackupPath().isNullOrBlank()) {
            DesktopDestinationStatus(
                DesktopDestinationSyncState.NOT_CONFIGURED,
                "Not configured"
            )
        } else cloudStatus(SECONDARY)

    fun rememberPrimaryCloudStatus(
        state: DesktopDestinationSyncState,
        message: String
    ) = rememberCloudStatus(PRIMARY, state, message)

    fun rememberSecondaryCloudStatus(
        state: DesktopDestinationSyncState,
        message: String
    ) = rememberCloudStatus(SECONDARY, state, message)

    fun clearSecondaryCloudStatus() {
        preferences.remove(cloudStateKey(SECONDARY))
        preferences.remove(cloudMessageKey(SECONDARY))
        preferences.remove(cloudUpdatedAtKey(SECONDARY))
        preferences.flush()
    }

    private fun cloudStatus(target: String): DesktopDestinationStatus {
        val state = runCatching {
            DesktopDestinationSyncState.valueOf(
                preferences.get(
                    cloudStateKey(target),
                    DesktopDestinationSyncState.PENDING.name
                )
            )
        }.getOrDefault(DesktopDestinationSyncState.PENDING)
        return DesktopDestinationStatus(
            state = state,
            message = preferences.get(cloudMessageKey(target), "Upload status not checked"),
            updatedAtEpochMs = preferences.getLong(cloudUpdatedAtKey(target), 0L)
                .takeIf { it > 0L }
        )
    }

    private fun rememberCloudStatus(
        target: String,
        state: DesktopDestinationSyncState,
        message: String
    ) {
        preferences.put(cloudStateKey(target), state.name)
        preferences.put(cloudMessageKey(target), message)
        preferences.putLong(cloudUpdatedAtKey(target), System.currentTimeMillis())
        preferences.flush()
    }

    private fun cloudStateKey(target: String) = "cloud_status:$target:state"
    private fun cloudMessageKey(target: String) = "cloud_status:$target:message"
    private fun cloudUpdatedAtKey(target: String) = "cloud_status:$target:updated_at"

    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEY_BACKUP_PATH = "backup_path"
    private const val KEY_SECONDARY_BACKUP_PATH = "secondary_backup_path"
    private const val KEY_AUTOMATIC_CLOUD_2_MIRROR = "automatic_cloud_2_mirror"
    private const val PRIMARY = "primary"
    private const val SECONDARY = "secondary"
}
