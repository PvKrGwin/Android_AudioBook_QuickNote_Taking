# M17 — Mobile-first reading and appearance

Baseline: tested M16 commit `b704a26f4abdb60c66be9bd06ac3213d41670edb`. M17 initially targeted Android; the continuation adds a corresponding Windows reading and appearance interface. M16 remains unchanged.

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
- Artwork combines original procedural full-screen vector illustrations with separately credited historical portrait assets when bundled.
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
- The M17 workflow imports missing images using standard Wikimedia 500px thumbnails, stops requests on throttling, preserves verified PNGs through a normal fast-forward commit on M17, and checks their manifest in both packages. If some sources remain inaccessible, it reports the exact count and builds a partial portrait collection with clearly labelled symbolic fallback. Local builds and installed apps do not fetch portraits or need internet for themes.
- Artwork remains strictly behind the interface and under the existing fixed-range contrast scrim. Modal surfaces remain opaque. No data, sync, recording, or desktop code is changed.
- Validation: verify each available portrait asset against the manifest; explicitly check whether all 25 have been acquired; manually review each theme on a phone at low/high artwork visibility, switch between portrait and non-portrait themes, and test modal foreground, notes, topics, recording and sync notices.

## Windows reading-first continuation
- The two platform title bars display the exact designer credit at 10sp (12sp line height), directly below Rider Notes and outside the scrolling/tab content.
- Windows now defaults to a flat newest-first Notes list, with optional media grouping, collapsible search, selection tools, quick playback and expandable full details. Independent Notes/Topics display modes and zoom, note sort and preview options, sidebar widths, folder and point expansion are stored in local preferences.
- Topics has an optional resizable folder panel, compact points, full detail expansion, expand/collapse-all and horizontally scrollable action rows. All existing cloud actions, recordings, transcripts, selection and editing remain available; cloud/recording transport is untouched.
- The same 58-theme catalog, procedural illustrations, contrast scrim and credited portrait asset directory are shared by Android and Windows. Each platform has a local personal-artwork picker, theme/visibility preference, and opaque modal surfaces. No cloud data schema changes.
- Build #11 failed because Wikimedia returned HTTP 429 for 15 full-resolution requests; the Android compile step was skipped. The new importer uses supported 500px thumbnails and stops on throttling rather than repeatedly retrying. Partial portrait availability is reported, not disguised as a full collection.
- CI builds and tests both applications, checks APK and desktop resource hashes, runs the packaged Windows startup smoke test, and produces Android APK, Windows portable ZIP and MSI. Manual device testing of scroll/zoom, theme readability, dialogs, playback, status notifications and sync is still required.
