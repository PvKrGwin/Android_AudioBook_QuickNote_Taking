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
        val source = snapshot.sourceZip.absoluteFile
        val remote = readableRemoteManifest(source)
        val openedRevision = snapshot.syncManifest?.revisionId
        val expectedRevision = forceAgainstRemote?.revisionId ?: openedRevision
        require(remote == null || remote.revisionId == expectedRevision) {
            "The Drive backup changed after it was opened (${remote?.deviceName ?: "another device"}). " +
                "Reopen it before publishing so those changes are not overwritten."
        }
        require(remote != null || snapshot.syncManifest?.deltaIndexSha256 == null) {
            "The previously published Cloud 1 state is unavailable. Wait for the provider before retrying."
        }
        val validatePrimary = unchangedPrimary(source, remote)
        val localEntries = DesktopDeltaJournal.reconcile(snapshot)
        val effectiveSecondaryOnly = secondaryOnly &&
            forceAgainstRemote == null &&
            localEntries.none { it.pendingUpload } &&
            remote != null
        val entries = if (effectiveSecondaryOnly) primaryEntries(source, requireNotNull(remote)) { localEntries }
            else localEntries
        val manifest = if (effectiveSecondaryOnly) {
            requireNotNull(remote)
        } else {
            SyncManifestCodec.next(forceAgainstRemote ?: snapshot.syncManifest).copy(
                deltaIndexSha256 = DesktopDeltaJournal.publishedIndexHash(entries)
            )
        }
        val deltaResult = DesktopDeltaCloudTransport.publish(
            snapshot = snapshot,
            entries = entries,
            manifest = manifest,
            secondaryZip = DesktopDeviceIdentity.secondaryBackupPath()?.let(::File),
            primaryAlreadyCurrent = effectiveSecondaryOnly,
            validatePrimary = validatePrimary
        )
        if (!effectiveSecondaryOnly) {
            SyncManifestCodec.write(File(snapshot.extractedRoot, SyncManifestCodec.FILE_NAME), manifest)
        }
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
        val remote = requireNotNull(readableRemoteManifest(source)) {
            "Cloud 1 revision metadata is unavailable; wait for the provider to finish syncing"
        }
        require(remote == acceptedManifest) {
            "Cloud 1 changed while it was being accepted. Reload the newest cloud version before mirroring Cloud 2."
        }
        val validatePrimary = unchangedPrimary(source, remote)
        // The Cloud 1 index is the canonical state of an accepted remote revision. Re-running
        // local reconciliation here can create false PC changes when Android and Windows
        // serialize an otherwise equivalent entity slightly differently. That used to reject
        // the automatic Cloud 2 mirror and could create a needless PC revision on retry.
        val entries = primaryEntries(source, remote, fallback = {
            DesktopDeltaJournal.reconcile(snapshot)
        })
        val deltaResult = DesktopDeltaCloudTransport.publish(
            snapshot = snapshot,
            entries = entries,
            manifest = acceptedManifest,
            secondaryZip = DesktopDeviceIdentity.secondaryBackupPath()?.let(::File),
            primaryAlreadyCurrent = true,
            validatePrimary = validatePrimary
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

    internal fun readableRemoteManifest(source: File): SyncManifest? {
        val folder = source.absoluteFile.parentFile
        val file = File(folder, SyncManifestCodec.SIBLING_FILE_NAME)
        val manifest = SyncManifestCodec.read(file)
        check(manifest != null || (!file.exists() && folder.list().orEmpty().none {
            it.startsWith("RiderNotes-previous-")
        })) {
            "Cloud 1 state is unavailable. Wait for the provider before retrying."
        }
        return manifest
    }

    private fun unchangedPrimary(source: File, manifest: SyncManifest?): () -> Unit {
        val lastModified = source.lastModified()
        val length = source.length()
        return {
            check(source.isFile && source.lastModified() == lastModified && source.length() == length &&
                readableRemoteManifest(source) == manifest) {
                "Cloud 1 changed before publication. Review its latest revision before syncing."
            }
        }
    }

    private fun primaryEntries(
        source: File,
        manifest: SyncManifest,
        fallback: () -> List<DesktopDeltaJournal.Entry>
    ): List<DesktopDeltaJournal.Entry> {
        val primaryIndex = File(source.parentFile, DesktopDeltaCloudTransport.INDEX_FILE)
        val entries = if (manifest.deltaIndexSha256 != null || primaryIndex.isFile) {
            DesktopDeltaCloudTransport.publishedEntries(source.parentFile, manifest)
        } else {
            fallback()
        }
        return entries.map { it.copy(pendingUpload = false) }
    }
}
