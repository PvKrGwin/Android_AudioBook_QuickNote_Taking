# M17 — Mobile-first reading and appearance

Baseline: tested M16 commit `b704a26f4abdb60c66be9bd06ac3213d41670edb`. Desktop remains M16; only Android appearance/navigation and UI settings are changed.

## Reading layout

- Notes opens first on a new install of the preferences; last selected tab is remembered.
- Notes defaults to a flat newest-first list (source/title grouping remains an option).
- Search collapses; refresh/import/export/delete selection move to More. All note and source actions remain reachable from expanded rows or group menus.
- Compact, Comfort and Detailed modes; four independent zoom presets for Notes and Topics.
- Notes list previews, source and date visibility, sorting, grouped expansion are persisted locally.
- Topics has compact breadcrumbs, View and Tools, persistent expanded/collapsed points and expand/collapse-all. Tools are in a scrollable dialog.
- Playing recordings expand their details for seek/stop/transcript highlighting.
- No changes to note storage format, cloud sync, conflict rules, recording or transcription engine.

## Appearance

- 46 entries: light, dark, AMOLED, frosted midnight; space/sky; Indian & Indian-origin Nobel scientists; Indian and global science/mathematics; divine/meditation; gurus; personal artwork.
- Artwork is original procedural full-screen vector illustration (scientific phenomena and symbolic spiritual art, not photographic portraits).
- Themes are selected from category previews. The artwork slider adjusts the protective dark scrim between 64% and 94%; reading cards retain protective surfaces. Rich text colors adapt only at display time; saved styles are unchanged.
- Import the user's own image through Android's image document picker; bounded decoding (long edge at most 1800px), copied privately into the app's no-backup directory. No artwork or preference is published to clouds. Personal painting has not been supplied.
- Controls retain accessible touch areas; symbol actions have descriptions where implemented.

## Acceptance checks on phone

- Upgrade in-place with the same signing key, keeping existing notes, recordings and cloud folders.
- Check empty/populated Notes, grouped/flat layouts, search, source link, selection and import/export/delete; expand transcript, edit, play/pause/seek/stop, pin, navigate from Topics to original note.
- Check Topics root/nested folders, tools, search/filter, select, add and edit points/recordings, expand/collapse-all; persistence after restart.
- Check all three reading modes and all four zoom levels per tab, on a small screen and with system font scaling.
- Check each theme category, opacity extremes, colored topic points, rich text, playback highlight, permission/low battery/storage/cloud/other-device indicators, dialogs and disabled controls.
- Verify cloud conflict read-only behavior, PC↔mobile notices, sync and automatic transcription still work.
- Import a local painting, restart, switch theme and return to it.
- Run Android and desktop regression tests; build APK. Device screenshots and contrast/interaction verification remain required before release.

## Build
Use `milestone-17-mobile-ui-themes` and the Mobile UI and themes workflow. Existing M16 Windows app is compatible with the unchanged sync format.
