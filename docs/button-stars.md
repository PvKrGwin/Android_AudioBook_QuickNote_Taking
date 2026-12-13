# Gold stars on mobile button clicks

An accepted button click emits a small gold-star burst from the control's border.
It uses the opening flourish's four-point glints, five-point stars, amber edge,
pale centre and warm halo. Eight to fourteen small stars rise 28–54 dp, drift and
rotate slightly, then fade within 850 ms at normal Android animation speed.
Partially clipped controls emit only from the visible part of their border.

## Coverage and behavior

The effect is connected through existing tactile feedback and a shared visual
hook for ordinary Material buttons. It covers Home, Notes, Topics, voice controls,
appearance, shared storage/transcript dialogs, menu buttons, theme cards and cloud
change links. Native backup and restore dialog buttons also supply their bounds.
Button actions, enabled state, touch/keyboard/accessibility handling, existing
sound and vibration preferences all retain their previous behavior. The visual
hook itself adds no sound, haptic feedback or gesture handler.

Compose controls snapshot their actual shape and current coordinate transform
when activated, including pressed scaling and scrolling. Native controls use
their visible bounds and background outline. A Drawable overlay draws above the
current window's content, so a rounded button or scrolling container does not
clip the rising particles. When a dialog or menu closes immediately, surviving
particles can continue on the still-visible activity at the same screen position
and animation age. No action waits for the effect.

## Lifetime and platform handling

Each active window has one finite animator, with at most four simultaneous bursts
and 56 particles. Shapes and random paths are fixed per burst. All particles,
callbacks and the effect's own overlay are removed when the burst completes or
the activity stops. Detached/hidden windows either transfer a surviving burst or
clean it up. Android's disabled-animation setting suppresses the effect, matching
the opening animation's behavior.

The shared button hook has a no-op default for desktop; Android provides its
renderer through `MobileAppearance`. CI compiles the desktop shared UI as well
as running Android unit tests and building the APK.

## Phone review

Check a Home button, a Topics button, a voice control, an appearance theme card
and a dismissing dialog/menu action. The stars should originate at the clicked
border, and repeated taps should leave the controls responsive. Verify a scrolled
button's origin and a dark/light theme. With system animations disabled, the
action should still work and the decorative burst should be absent.
