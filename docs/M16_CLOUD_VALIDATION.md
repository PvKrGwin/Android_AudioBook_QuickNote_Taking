# M16 cross-device/cloud regression matrix

Keep the tested M15 branch as the rollback baseline. M16 adds advisory device status and checksum-verified repair sidecars; neither participates in the note revision or edit gate.

## Release gate

- Run `gradle :app:testDebugUnitTest :desktopApp:test`.
- Build the APK and portable Windows package; run the existing packaged Windows startup smoke test.
- Exercise the following on actual configured devices. Unit tests and successful packaging do not establish provider behavior.

| Configuration / fault | Expected result |
| --- | --- |
| Neither cloud linked | Local notes, recording, playback, Scrib and editing work; no advisory/repair I/O. |
| Both apps only Cloud 1 | Own pending/clear notices visible to the other app; ordinary sync unchanged. |
| Phone C1 only, PC C1+C2, relay ON | PC relays C1 notices including clears; own notice goes to both clouds. |
| Both apps C1+C2, relay OFF | Each publishes its own notice independently; no foreign relay. Newest valid peer status wins. |
| Both apps C1+C2, relay ON | Relay must not overwrite a newer visible secondary status. Duplicate alerts suppressed. |
| C1 temporarily unavailable | Actual content sync retains C1 authority. Advisory status may reach linked C2. |
| C2 temporarily unavailable | C1 still usable. C2 notices retry independently when accessible. |
| Concurrent edits | Both devices show advisory notices and can edit; only actual revision conflicts invoke the existing write gate. |
| Offline edits / reconnect | Latest local pending status is advertised after connectivity returns. No instantaneous delivery guarantee. |
| Restart with pending changes | Existing local recovery and advisory state retained; no duplicate alerts for the same episode. |
| Missing/corrupt delta | Accept only exact size+SHA-256 bytes from either cloud or a valid local copy. Reject wrong bytes. |
| Two simultaneous missing objects | Separate revision-bound repair request files; both peers may serve verified bytes. |
| Cloud storage full | Existing data/storage protections preserved; peers see storage-full status when connectivity permits. |
| Cloud 1 current, C2 upload incomplete | Separate mirror-pending or storage-full status; do not falsely advertise all uploads complete. |
| Device inactive | Old reports are shown as last-known after 24 hours, not as fresh pending warnings. |
| Cloud link removed/replaced | Best-effort retirement of the own marker in the former folder; if unreachable, freshness aging handles the old report. |
| New edits after clear | New episode, one new notification. |
| Mixed old/new clients | Existing notice JSON fields remain readable; legacy PC repair handler retained; new reverse repair requires both updated clients. |

### Invariants

- Cloud 1 remains authoritative for note revisions.
- Alternate cloud recovery supplies bytes only, never a competing manifest.
- Repair responders validate the current published index, revision, path, length and SHA-256; no arbitrary local path reads.
- No repair or status sidecar updates the backup ZIP, data revision, conflict gate, journal or local dirty flag.
- A repair receipt records verified staging/read-back, not guaranteed provider propagation.
- Provider delays and Android background scheduling remain external constraints.
