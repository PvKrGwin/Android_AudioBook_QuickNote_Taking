# Milestone 14: conflict read-only mode and change preview

Milestone 14 makes revision handling visible and prevents a device from adding more work to an
unresolved cloud conflict.

## Behaviour

- When Cloud 1 contains a newer unresolved revision, Android and Windows enter read-only mode.
  Reading, searching, folder navigation, copying text, opening links, and recording playback remain
  available. Recording, adding, editing, deleting, moving, starring, highlighting, importing, and
  other cloud-synchronized mutations are blocked until the existing conflict choice completes.
- A red **Sync now / upload recommended** action has a neighbouring expand control. It shows a brief
  Notes and Topics summary of the local changes waiting for upload, including recording additions or
  deletions, folder and point changes, star state, colour highlights, moves, and reordering where the
  local journal contains that detail.
- Accepting an authoritative Android Cloud 1 revision no longer runs PC reconciliation before the
  automatic Cloud 2 mirror. The PC mirrors Cloud 1's canonical delta index and immutable objects
  directly. This avoids false “unpublished PC changes” and does not create a new PC revision merely
  because Windows accepted a phone revision.
- Consequently, a phone upload accepted by the PC does not bounce back to the phone as a newly
  authored PC revision. A new PC revision is created only for genuine PC edits or an explicit merge.

## Cloud authority

Cloud 1 remains authoritative for normal revision checks. Cloud 2 remains a write-through recovery
mirror unless PC automatic Cloud 2 mirroring is disabled. A Cloud 2 repair copies the full recovery
checkpoint, canonical delta index, all required delta objects, and revision metadata.
