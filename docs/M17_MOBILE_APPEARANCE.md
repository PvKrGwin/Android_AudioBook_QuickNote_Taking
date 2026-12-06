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

- 45 original entries (58 after the continuation): light, dark, AMOLED, frosted midnight; space/sky; Indian & Indian-origin Nobel scientists; Indian and global science/mathematics; divine/meditation; gurus; personal artwork.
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

## M17 continuation: portrait, devotional and Indian architecture art

- The catalog contains 58 selectable themes, with all original IDs unchanged.
- 25 scientist, mathematician and philosopher themes have explicitly sourced archival photos, historic paintings or photographs of traditional sculptures. Bhaskara II and Madhava use clearly labelled imagined scholar illustrations because no reliable likeness was identified.
- Nikola Tesla retains Wardenclyffe Tower, static branching lightning, wireless rings and AC traces; his Sarony photographic portrait occupies the upper-left.
- Six additional original devotional artworks: Krishna reading, Saraswathi with veena and scripture, Ganapathi reading, serene Vishnu, radiant Vishwaroopa and Rama reading. Existing symbolic versions are kept.
- Seven new Indian temple architecture themes: Hoysala, Dravidian, Tamil gopuram, Nagara, mandapa, lamp-lit corridor and sanctum dawn. These are original architecture-inspired artworks rather than photographs of named monuments.
- Portraits are generated from curated source images (see PortraitCatalog.kt) with bounded resolution, feathered edges and a SHA-256 manifest. The same image file licenses apply to the adapted assets. Credits and rights links are available in Appearance > Artwork credits.
- The mobile workflow imports missing images once, verifies the PNGs, commits the offline assets to M17 only via a normal fast-forward push, and verifies the resulting APK contains each expected image. Local Android builds and the installed app do not fetch portraits or need internet for themes.
- Artwork remains strictly behind the interface and under the existing fixed-range contrast scrim. Modal surfaces remain opaque. No data, sync, recording, or desktop code is changed.
- Validation: verify all 25 portrait assets in the built APK; manually review each theme on a phone at low/high artwork visibility, switch between portrait and non-portrait themes, and test modal foreground, notes, topics, recording and sync notices.
