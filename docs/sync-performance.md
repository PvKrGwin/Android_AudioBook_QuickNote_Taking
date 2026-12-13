# Android upload performance

Small uploads still involve more than transferring the changed audio bytes.
Android's selected cloud folder is accessed through its DocumentsProvider, and
Rider Notes stages files, reads their bytes back, checks for concurrent cloud
changes, then publishes the verified index and revision. A full checkpoint or
an out-of-date Cloud 2 mirror can add local preparation or recovery work.

## Changes in this update

- Upload directory reads now request document ID, name and MIME type together in
  one provider query. `DocumentFile.findFile` previously listed children and
  retrieved their names individually. Repeating that search for each uploaded
  object and publication check made cost grow with existing folder contents,
  even when the changed file was small.
- A directory snapshot serves its related named lookups in memory. Publication
  takes a new snapshot immediately before changing canonical names, and another
  fresh snapshot to confirm each published name. No directory listing is cached
  across uploads or reused for the final conflict check.
- Duplicate canonical names, wrong document types and a provider listing marked
  as still loading fail closed. Staged cleanup still touches only names belonging
  to that transaction. Rename rollback and interrupted-publication recovery stay
  in place.
- Every uploaded file still gets full SHA-256/size readback verification. Existing
  content-addressed objects are also verified before they are reused. The update
  removes repeated metadata calls, not data-integrity checks or cloud conflicts.
- UI status refreshes now use a folder label remembered by the cloud worker.
  They no longer query the cloud provider for its name on each preference change.
  Labels are bound to the exact selected URI and cleared when a destination
  changes or is removed. A later worker refresh can pick up a renamed folder.

The fake-provider regression test supplies 1,000 child entries. Multiple named
lookups and 30 repeated lookups make one query. A publication verification makes
the second, fresh query; replacing a canonical document is then rejected on a
third fresh query. Tests also cover new/missing canonical entries, duplicates,
wrong types, loading listings and snapshot immutability. This is query-count
evidence, not a measured phone/cloud upload speedup.

## Timings visible on the phone

In **Home → Cloud backup and manual upload**, expand **Show last upload timings**.
The most recent manual upload records:

| Phase | Includes |
| --- | --- |
| Waiting to start | Time queued before the worker began |
| Checking cloud | Folder access and initial publication/directory checks |
| Preparing | Local journal reconciliation and a fresh checkpoint when needed |
| Sending files | Creating staged files and writing bytes through the provider |
| Verifying | Reading staged/existing object bytes and checking their hashes |
| Publishing | Final concurrent-change checks, renames, published-name checks and rollback-copy cleanup |
| Total | Queue wait plus the worker's observed upload elapsed time |

Active status also names the current phase. Detailed summaries are written to
Android Logcat with tag `RiderNotesSync`, including failed operations that reached
the timed upload path. Reports are bound to the Cloud 1/Cloud 2 URI pair captured
when the worker starts; a late completion from old folders cannot appear in the
current folders' details. Same-folder failure reports remain available.
Phase totals cover the instrumented work; small bookkeeping
and some recovery/mirror preparation may appear only in Total. Timings combine
Cloud 1 and Cloud 2 when both are configured.

Fast internet cannot eliminate every delay inside a cloud provider. A write or
readback can wait for provider processing; publication can require several cloud
operations; Android can delay queued work. The next phone run will show which
phase accounts for any remaining delay. No fixed speedup or wall-clock upload
deadline is claimed by this change.
