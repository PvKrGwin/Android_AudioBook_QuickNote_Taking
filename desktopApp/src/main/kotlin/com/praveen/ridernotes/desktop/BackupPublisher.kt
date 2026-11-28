package com.praveen.ridernotes.desktop

import java.io.File

object BackupPublisher {
    data class PublishResult(
        val snapshot: BackupSnapshot,
        val secondaryMirrored: Boolean,
        val primaryUpdated: Boolean = true,
        val secondaryRepaired: Boolean = false,
        val secondaryError: String? = null
    )

    fun publish(
        snapshot: BackupSnapshot,
        forceAgainstRemote: SyncManifest? = null
    ): BackupSnapshot = publishDetailed(snapshot, forceAgainstRemote).snapshot

    fun publishDetailed(
        snapshot: BackupSnapshot,
        forceAgainstRemote: SyncManifest? = null,
        secondaryOnly: Boolean = false
    ): PublishResult {
        val remote = remoteManifestFor(snapshot.sourceZip)
        val openedRevision = snapshot.syncManifest?.revisionId
        val expectedRevision = forceAgainstRemote?.revisionId ?: openedRevision
        require(remote == null || remote.revisionId == expectedRevision) {
            "The Drive backup changed after it was opened (${remote?.deviceName ?: "another device"}). " +
                "Reopen it before publishing so those changes are not overwritten."
        }
        val entries = DesktopDeltaJournal.reconcile(snapshot)
        val effectiveSecondaryOnly = secondaryOnly &&
            forceAgainstRemote == null &&
            entries.none { it.pendingUpload } &&
            (snapshot.syncManifest ?: remote) != null
        val manifest = if (effectiveSecondaryOnly) {
            requireNotNull(snapshot.syncManifest ?: remote) {
                "Cloud 1 has no revision baseline yet; run a normal synchronization"
            }
        } else {
            SyncManifestCodec.next(forceAgainstRemote ?: snapshot.syncManifest).also { next ->
                SyncManifestCodec.write(
                    File(snapshot.extractedRoot, SyncManifestCodec.FILE_NAME),
                    next
                )
            }
        }
        val source = snapshot.sourceZip.absoluteFile
        val deltaResult = DesktopDeltaCloudTransport.publish(
            snapshot = snapshot,
            entries = entries,
            manifest = manifest,
            secondaryZip = DesktopDeviceIdentity.secondaryBackupPath()?.let(::File),
            primaryAlreadyCurrent = effectiveSecondaryOnly
        )
        DesktopDeltaJournal.write(
            File(snapshot.extractedRoot, DesktopDeltaJournal.FILE_NAME),
            entries.map { it.copy(pendingUpload = false) }
        )
        DesktopDeviceIdentity.rememberBackupPath(source.absolutePath)
        val secondary = DesktopDeviceIdentity.secondaryBackupPath()
            ?.let(::File)
            ?.absoluteFile
            ?.takeUnless { target ->
                runCatching { target.canonicalFile == source.canonicalFile }.getOrDefault(false)
            }
        return PublishResult(
            snapshot = BackupImporter.reload(snapshot),
            secondaryMirrored = secondary != null && deltaResult.secondaryMirrored,
            primaryUpdated = !effectiveSecondaryOnly,
            secondaryRepaired = secondary != null && deltaResult.secondaryRepaired,
            secondaryError = deltaResult.secondaryError
        )
    }

    fun remoteManifestFor(zipFile: File): SyncManifest? =
        SyncManifestCodec.read(File(zipFile.parentFile, SyncManifestCodec.SIBLING_FILE_NAME))

}
