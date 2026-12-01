package com.praveen.ridernotes.desktop

/** Prevents the four-second cloud watcher from notifying repeatedly for one revision. */
class DesktopRevisionNotificationGate {
    private var acknowledgedKey: String? = null
    private var notifiedKey: String? = null

    fun acknowledge(revisionKey: String?) {
        if (revisionKey == null) return
        acknowledgedKey = revisionKey
        notifiedKey = revisionKey
    }

    fun shouldNotify(health: DesktopSyncHealth, revisionKey: String?): Boolean {
        if (health != DesktopSyncHealth.NEW_CLOUD_VERSION || revisionKey == null) return false
        if (revisionKey == acknowledgedKey || revisionKey == notifiedKey) return false
        notifiedKey = revisionKey
        return true
    }

    companion object {
        fun revisionKey(
            observation: DesktopSyncObservation,
            snapshot: BackupSnapshot
        ): String? = observation.remoteRevision?.revisionId
            ?: if (observation.health == DesktopSyncHealth.NEW_CLOUD_VERSION) {
                "zip:${snapshot.sourceZip.lastModified()}:${snapshot.sourceZip.length()}"
            } else null
    }
}
