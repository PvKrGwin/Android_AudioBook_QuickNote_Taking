package com.praveen.ridernotes.desktop

import java.io.File

object BackupPublisher {
    data class PublishResult(
        val snapshot: BackupSnapshot,
        val secondaryMirrored: Boolean,
        val primaryUpdated: Boolean = true,
        val secondaryRepaired: Boolean = false,
        val secondaryError: String? = null,
        val secondaryStorageFull: Boolean = false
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
            SyncManifestCodec.next(forceAgainstRemote ?: snapshot.syncManifest).copy(
                deltaIndexSha256 = DesktopDeltaJournal.publishedIndexHash(entries)
            ).also { next ->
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
            secondaryError = deltaResult.secondaryError,
            secondaryStorageFull = deltaResult.secondaryStorageFull
        )
    }

    /**
     * Mirrors an already accepted Cloud 1 revision to Cloud 2 without writing Cloud 1 or
     * creating a new revision. This is used after the PC reloads a revision produced by the
     * phone or another PC.
     */
    fun mirrorSecondaryFromPrimary(snapshot: BackupSnapshot): PublishResult {
        val source = snapshot.sourceZip.absoluteFile
        val acceptedManifest = requireNotNull(snapshot.syncManifest) {
            "Cloud 1 has no revision baseline yet; run a normal synchronization"
        }
        val remote = requireNotNull(remoteManifestFor(source)) {
            "Cloud 1 revision metadata is unavailable; wait for the provider to finish syncing"
        }
        require(remote.revisionId == acceptedManifest.revisionId) {
            "Cloud 1 changed while it was being accepted. Reload the newest cloud version before mirroring Cloud 2."
        }
        // The Cloud 1 index is the canonical state of an accepted remote revision. Re-running
        // local reconciliation here can create false PC changes when Android and Windows
        // serialize an otherwise equivalent entity slightly differently. That used to reject
        // the automatic Cloud 2 mirror and could create a needless PC revision on retry.
        val primaryIndex = File(source.parentFile, DesktopDeltaCloudTransport.INDEX_FILE)
        val entries = if (primaryIndex.isFile) {
            DesktopDeltaJournal.read(primaryIndex).map { it.copy(pendingUpload = false) }
        } else {
            // Legacy checkpoint without a delta index: establish a non-pending mirror baseline.
            DesktopDeltaJournal.reconcile(snapshot).map { it.copy(pendingUpload = false) }
        }
        val deltaResult = DesktopDeltaCloudTransport.publish(
            snapshot = snapshot,
            entries = entries,
            manifest = acceptedManifest,
            secondaryZip = DesktopDeviceIdentity.secondaryBackupPath()?.let(::File),
            primaryAlreadyCurrent = true
        )
        DesktopDeltaJournal.write(
            File(snapshot.extractedRoot, DesktopDeltaJournal.FILE_NAME),
            entries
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
            primaryUpdated = false,
            secondaryRepaired = secondary != null && deltaResult.secondaryRepaired,
            secondaryError = deltaResult.secondaryError,
            secondaryStorageFull = deltaResult.secondaryStorageFull
        )
    }

    fun remoteManifestFor(zipFile: File): SyncManifest? =
        SyncManifestCodec.read(File(zipFile.parentFile, SyncManifestCodec.SIBLING_FILE_NAME))

}
