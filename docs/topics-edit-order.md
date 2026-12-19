# Topic point source actions and edit order

## Mobile source actions

Expand a recorded Topic point, or open its **Point options**, to use the same
source navigation as Notes:

- **Open video at this time** opens the saved source link at the recording's
  media position when that link is available.
- **Search title in YouTube** or **Search title in YouTube Music** uses the saved
  source title and service when supported.
- A web-link Topic point also has **Open link** in Point options.

These actions use the recording's existing source information. They work for
Topic-only recordings too and do not require downloading the note's audio first.
Source actions remain available in expanded details during read-only sync review;
the existing editing restrictions on Point options remain in place.

## Point order on Android and PC

Folders and subfolders remain alphabetical. Points inside every folder and
subfolder default to latest edits first. Use the up and down arrows beside the
expand button to trade places with the previous or next visible point. The
unavailable direction is disabled at either end. A move changes only this
folder, including when a point is linked elsewhere.

Within one folder a filter leaves hidden points in their original positions.
Open a single folder to reorder results that span different folders. The
visible point numbers always follow the displayed order.

Creating or adding a point puts it among the newest entries. Changing a point's
heading, content, link, rich text, additional notes, attachment, star or colour
updates its edit time. Editing a shared Topic item affects its display position
in every folder that links that item; a placement's star or colour belongs to
that placement. Opening a point, playing its audio, downloading a file or
refreshing/syncing the library does not count as a point edit. Editing a separate
source note in Notes does not change the Topic point's own heading or edit time.

Moving a point preserves edit times. New and subsequently edited points still
appear at the top. Other points keep their relative order.

Older data has no dedicated point edit timestamp. Those entries fall back to
their creation time until a subsequent point edit supplies an edit timestamp.
Historical edit times are not invented from file download or sync times.

## Persistence

Both apps preserve the optional `updatedAt` field on Topic items and placements
in the library JSON, backups and Topic delta payloads. Missing legacy timestamps
read as zero and are omitted on serialization. Local changes stamp the affected
records; loading, exporting, restoring and applying remote changes preserve
the supplied timestamps. Saving an unchanged edit or selecting the same star or
colour value does not refresh its timestamp.

The default sort key is the maximum of item creation time, item edit time and placement
edit time, descending. Ties use creation time descending, then legacy placement
order and placement ID ascending, so an unchanged library has a stable order.

When two placements swap, each takes the other display position, including
the tie-breakers. The optional JSON fields `positionForEdit`, `positionEdited`,
`positionCreated` and `positionId` travel with the placement. The saved position
applies only while its edit timestamp matches the current one. Use the updated
clients on both devices to preserve manual order through sync.

The Topics build runs Android and desktop tests, produces the Android APK, and
packages a Windows portable app with its Java runtime and a launcher startup
check.
