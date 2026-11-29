# Milestone 13: provider-neutral incremental sync

Milestone 13 keeps `RiderNotes_Full_Backup.zip` as the portable recovery and migration
format. Routine synchronization uses per-entity deltas so adding one transcript,
renaming one folder, or changing one Topic point does not require uploading every recording.

Ordinary synchronization leaves `RiderNotes_Full_Backup.zip` unchanged. The provider folder
stores `RiderNotes_Delta_Index.json` and immutable, content-addressed files inside
`RiderNotes_Delta_Objects`. Mobile and PC overlay that index on the checkpoint when loading,
so only a new/changed recording, transcript, attachment, or small metadata index is transferred.
**Create fresh full backup** is the explicit checkpoint/compaction action.

The first Milestone 13 upload is a one-time baseline migration. The phone refreshes the full ZIP
once as the authoritative checkpoint; the PC can reuse an existing checkpoint after verifying
its contents by hash. Both create the canonical index without duplicating historic files already
inside the checkpoint. Cloud 2 receives the same checkpoint/index baseline; later syncs transfer
only missing objects.

## Safety rules

- Existing ZIP backups remain readable and are never deleted by migration.
- Every editable entity has a stable ID and its own revision chain.
- Every file revision contains a SHA-256 content hash. File time and size are diagnostic
  information only and never decide which copy wins.
- Deletions are retained as tombstones so an offline device cannot recreate deleted data.
- Revision ancestry establishes which copy is newer, including several offline edits made
  before the next synchronization.
- Two revisions descending independently from the same parent are a conflict. Neither side
  silently overwrites the other.
- Full ZIP creation remains a deliberate manual/monthly recovery action.
- Cloud 1 remains the sole authority for routine reading, revision checks, and startup.
- Cloud 2 is an optional write-through mirror and explicit disaster-recovery source. It never
  silently supersedes Cloud 1.
- When the PC accepts a newer Cloud 1 revision during startup, Reload cloud version, Use cloud,
  or replacement from Cloud 1, it immediately compares and repairs Cloud 2 from that accepted
  revision. This follow-up is Cloud-2-only: it never advances or rewrites Cloud 1.
- PC automatic Cloud 2 mirroring is enabled by default and can be disabled with its Backup &
  cloud checkbox when both the Android and PC apps have independent direct Cloud 2 access.
- The Windows companion registers **Ctrl+Alt+N** as a global Add media note shortcut, including
  while its window is minimized to the notification area.
- Each newly detected Cloud 1 revision produces at most one tray notification. Loading, merging,
  publishing, or explicitly postponing that revision acknowledges it and stops repeated alerts.
- Cloud 1 and Cloud 2 keep independent persistent upload states. A partial failure identifies
  the failed destination, leaves the overall sync incomplete, and keeps a safe retry available.
  Cloud 1 still completes when only Cloud 2 is unavailable.
- Before writing Cloud 2, each app compares its revision/baseline with the last authoritative
  Cloud 1 base. A missing, stale, or previously failed Cloud 2 is re-seeded from Cloud 1 and its
  required content-addressed objects are verified or recopied. Cloud 2 drift is repair work,
  never a data conflict and never a reason to roll Cloud 1 backward.
- If Cloud 2 repair fails, Cloud 1 and the local journal remain acknowledged at the successful
  Cloud 1 revision. The separate Cloud 2 failure indicator stays visible, and Retry rebuilds the
  mirror without creating unnecessary Cloud 1 revisions while Cloud 2 is disconnected.
- A Cloud-2-only retry is automatically promoted to a normal Cloud-1-first synchronization when
  reconciliation discovers pending local revisions. The mirror can never block those changes.
- Upgraded mobile installations whose saved cloud folder predates per-cloud status tracking expose
  a usable **Verify pending cloud upload** action instead of leaving Cloud 1 permanently Pending.
- Android reports completion only after each configured document-provider write returns
  successfully. The PC reports when each local synchronized folder is written; Google Drive or
  OneDrive must still report **Up to date** before another device begins editing.
- Replacing local data from either cloud always requires choosing the source and confirming
  the destructive replacement. Existing local data receives a safety backup first.
- A newly configured cloud location is inspected for `RiderNotes_Full_Backup.zip`; the app
  asks before adopting an existing backup as the device's starting copy.
- While online, a known newer Cloud 1 revision gates every new user write. Media transport
  actions (play/pause, rewind, and forward) remain immediate. A recording/media-note request
  preserves the paused media identity and timestamp, opens the existing conflict choices, and
  resumes automatically only after the cloud-versus-local decision succeeds.

## Tracked entities

- Topic groups and subgroup hierarchy
- Topic items, rich text, links, and additional notes
- Topic placements, order, stars, and colours
- Colour legend meanings
- Recording audio and metadata
- Completed transcripts
- Topic attachments

## Rollout

1. **Foundation (complete):** mobile and PC create the same durable per-entity journal; full ZIPs carry
   that journal for backward-compatible migration.
2. **Delta transport (complete):** upload/download only changed blobs, entity records, and tombstones to
   the selected provider. The current Drive folder remains supported.
3. **Conflict UI:** show independent edits side by side and offer keep local, keep remote, or
   keep both where appropriate.
4. **Storage adapters:** use the same protocol for Google Drive, Backblaze B2, or a home-cloud
   endpoint without changing Rider Notes data models.

The provider folder URL is user configuration and is not hard-coded into the app or committed
to the repository.
