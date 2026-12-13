# Rider Notes brand entrance

## Motion

The Android header gets one 3-second introduction: a teal-and-gold scooter crosses
the small lane below the Rider Notes title, a soft warm smoke trail drifts upward,
and the letters briefly lean in sequence as it passes. Each letter reacts when
the scooter reaches its measured horizontal position, then settles with a small
rebound. This follows the scooter position rather than a fixed stagger by letter
index, so different title widths and font sizes retain the same timing relation.
The scooter and smoke disappear; the title and the existing designer credit stay
readable.

Near the end of the opening sequence, a golden star flourish rises from the bottom
of the app surface to the top. Three sparse lightning-like trunks sprout connected
side branches, with stars at their leading edges and a soft amber/gold afterglow.
The branch layout is random for each new launch but stable during drawing. It
starts around 1.9 seconds after opening, reaches the top around 4.2 seconds, and
fades completely by 5.2 seconds. It runs once at launch, including when a Notes or
Topics tab is restored. The overlay has no input handlers and leaves the UI usable.

The first visit to Home gets a separate 2.8-second Ganesha entrance. A transparent
foreground rider arrives over a teal stage with gold speed ribbons and wheel-rim
highlights, settles, then blends into the existing `rider_notes_logo.webp` image.
A single light sweep completes the transition. The final image is the existing
logo rather than a permanently altered version of the artwork.

These are native Compose graphics. There is no video decoder, sound effect,
network request, microphone use, or full-screen loading screen. The controls
remain usable. Saveable flags outside the Home lazy item prevent replay after
scrolling, tab changes or activity recreation. Pausing an entrance settles it;
Android's disabled-animation setting skips directly to the finished frame.

## Artwork

`app/src/main/res/drawable-nodpi/rider_notes_mascot_motion.png` is an RGBA foreground
derived from the existing repository logo with the built-in image generation
tool. Its transparent margins preserve the original composition for the final
crossfade. It is not a new app icon. The original logo is unchanged.

- Dimensions: 1254 x 1254
- SHA-256: `b88766071b8df2e0459bd4d822e06c09d9a6b6aec30df78d66257f061b5892e1`
- Source: `app/src/main/res/drawable/rider_notes_logo.webp`
- Method: built-in image generation, transparent background enabled

Prompt used:

> Use case: background-extraction. Asset type: transparent foreground sprite for a
> premium Android app launch animation. Edit the attached existing Rider Notes
> logo. Extract only the existing smiling child Ganesha riding the teal scooter,
> including his golden crown, coral orange scarf flowing to the left, orange
> clothing, hands, feet, scooter wheels, mirrors, lamp, and a subtle soft gold
> halo. Preserve exactly the illustrated identity, pose, proportions, colors,
> direction, object locations and original composition. The character and scooter
> must remain at their original positions and scale on the same square canvas;
> do not center, reframe, zoom, enlarge or redesign. On a 512 reference canvas the
> rider/scooter occupy approximately x110 to444 and y30 to395; retain those same
> proportions and leave the bottom title area empty and transparent. Remove the
> rounded dark teal square/background, floating notepaper, Om symbol, all
> decorative background strokes, all Rider Notes lettering, and all four bottom
> media icons. Actual transparent alpha background, including empty margins; no
> new background, no checkerboard painted into the image, no text, no watermark.
> Clean high quality edge antialiasing and preserve the original premium polished
> cartoon rendering. Output square transparent PNG preferably1024x1024.

## Device review

Open a fresh activity, then visit Home if a different tab was restored. Check the
header entrance, per-letter lean and the Ganesha-to-logo transition together with
the Chit-Chat Notes voice commands. Watch the bottom-to-top star trails and their
complete fade. Confirm the final still, readable title/credit, and that switching
tabs, scrolling back to the logo and returning from microphone permission do not
restart the motion. With Android animations disabled, the settled UI should show
immediately without the flourish. A successful build validates Kotlin/resources;
the appearance and smoothness on the phone still need device review.
