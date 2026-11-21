# Motion: iOS-style, smooth and fluid

**Status:** owner direction, 2026-11-21: "iOS style smooth and fluid animations, following the best animation principles". Build it on top of the v2 design (main; the v3 refinement was rejected on 2026-11-21, so no D-DIN, TextRole or v3 styling). It merges after the owner has watched recordings of the real app.

**Precedence:** docs/REQUIREMENTS.md wins over this file (section L is the summary of this file). In particular A3/A4/A11 (the glow drift never stops and is not a UI movement; its opacity is 0.39 parked, rising linearly with speed to 0.47 at 126 km/h and above, and 0.75 × that at night: about 0.29 to 0.35), G3 (nothing covers or dims the Waze map, except the volume bar) and the lockouts are unchanged. Motion never delays information or input.

## What "iOS feel" means here

1. **Springs, not timers.** Every UI movement is a spring described by a *response* (how long it feels) and a *damping* (how much it overshoots). No linear easing and no fixed-duration tweens for movement. The only time-based animations are colour crossfades (song colours) and the A4 glow drift, which is its own continuous system.
2. **Interruptible, with momentum.** Any animation can be retargeted halfway. It continues from where it is, at the speed it has, and never jumps or restarts. A fast double press, a quick knob turn or a volume wheel spun quickly all glide to the latest target.
3. **Immediate response.** The press state shows on finger-down, within one frame. The action happens right away; animation is never a wait before the action. Navigation commits instantly and the content animates in.
4. **Spatial continuity.** Things come from where they live and go back there. The rail lives at the right edge, nearest the driver. The volume bar slides in from the right edge, over the rail. Banners drop from the top. The active rail item slides to the new item. The artwork flies from the music card into Media. The call card turns into the call banner.
5. **Enter softly, leave quickly.** Things arrive with a decelerating spring. They leave faster, about 60% of the arrival time, without overshoot.
6. **One thing moves at a time.** A single primary movement per change. Secondary items follow by at most 30 ms each and never more than 4 in a row.
7. **Direct manipulation.** Anything that scrolls or drags follows the finger 1:1. On release it keeps the finger's velocity, with iOS deceleration, and it rubber-bands at the edges.
8. **Small and quiet.** Travel distances are short (24 to 40 px), scale changes are small (0.94 to 1.06), and nothing spins, flashes or loops for decoration. The music card's song colour and glow stay the one expressive thing (A3).
9. **Live numbers don't move.** Values that update faster than once a second (speed, RPM, call timer seconds, progress) are never animated: they snap, so they read instantly. Slow values (clock minute, outside temperature, range, average speed, odometer, trip time) roll their changed digits like iOS's numeric text.
10. **Smooth or nothing.** It holds the panel's full 47.35 Hz on the MT6771, or it doesn't ship. See Performance.

## Driving rules

The driver glances for under a second; motion in the corner of the eye pulls the eye. While moving (DrivingState moving, the same signal as the lockouts):

- No overshoot anywhere: every spring is critically damped (damping 1.0). The *bouncy* token becomes *smooth*.
- Page changes and track changes are a crossfade only, with no travel.
- Overlay travel is halved. A banner fades in from 40 px above, instead of from off screen.
- No staggers and no settle animation on return to Home.
- The artwork flight (Home to Media) becomes a crossfade.
- Safety alerts and warnings are fully legible within 150 ms, moving or parked. Their alpha reaches 0.9 within 150 ms, with no overshoot ever.

**Reduce motion:** when the system animator duration scale is 0 (Developer options), every movement becomes a short alpha-only crossfade. Screenshot tests keep `LocalAnimate = false` (final frames only).

## Tokens

Compose `spring(dampingRatio, stiffness)` with mass 1. Stiffness = (2π / response)².

| Token | Response | Damping | Stiffness | Used for |
| --- | --- | --- | --- | --- |
| press | 0.20 s | 1.0 | 987 | Press-down scale |
| release | 0.35 s | 0.75 (1.0 moving) | 322 | Spring back after a press |
| snappy | 0.30 s | 0.85 (1.0 moving) | 439 | Rail indicator, knob focus ring, volume level, banners in, small toggles |
| smooth | 0.45 s | 1.0 | 195 | Pages in, call card in, track change, stale/fresh, settle |
| gentle | 0.55 s | 0.90 (1.0 moving) | 130 | Big surfaces: artwork flight, artwork pause scale, call card to banner |
| bouncy | 0.40 s | 0.70 (smooth moving) | 247 | Parked only: play/pause icon, heart, toggles that confirm |
| exit | 0.25 s | 1.0 | 632 | Everything leaving |

Visibility thresholds: 0.5 px for offsets, 0.002 for alpha, 0.0005 for scale.

| Distance or scale | Parked | Moving |
| --- | --- | --- |
| Page shift (rail direction) | 24 px | 0 |
| Track change text shift (skip direction) | 24 px | 0 |
| Banner travel | From off the top edge | 40 px |
| Volume bar travel | From off the right edge | Same (it is small) |
| Press scale: controls up to 200 px | 0.96 | 0.96 |
| Press scale: cards and rows over 200 px | 0.98 | 0.98 |
| Call card arrival | Scale 1.06 to 1 | Scale 1.03 to 1 |
| Digit roll | 0.4 em | 0.4 em |

**Colour (time-based, ease-in-out):** music card tint 900 ms, glow colours 1.5 s (the glow's opacity follows A3/A11 and its drift is A4's own loop, neither is a token). The card lands first and the room follows. Status colours (car card turning amber or red) use 300 ms. Wake from standby: the glow fades in over 600 ms instead of popping.

## Catalogue

| Moment | What moves | Spec |
| --- | --- | --- |
| Any press | The pressed control scales down on finger-down, then springs back on release or cancel. Full-screen backdrops (the dim behind the call card) never scale. | press / release |
| Rail item change | One metal pill slides from the old item to the new one; icon tints crossfade as it passes. Replaces per-tile metal fills. | snappy |
| Page change | The new page fades in, shifted 24 px along the rail direction (going down the rail, it rises; going up, it drops). The old page fades out faster with half the shift. Apps to Settings is a push: 120 px from the right. Never touches the Waze panel. | smooth in, exit out |
| Knob focus | The focus ring glides between items in a list or grid. It fades and settles in (scale 1.04 to 1) when it first appears, and fades out when cleared. Stays clearly visible at every frame. | snappy |
| Call arrives | The backdrop fades in. The card fades in from scale 1.06 (an iOS alert). | smooth |
| Call answered | The card morphs into the active-call banner (shared bounds); its contents crossfade. | gentle |
| Call ends, alert dismissed | Fades out with scale 0.96, or slides back up for banners. | exit |
| Banners (warning, safety, route, active call) | Drop from the top edge and slide back up when done. | snappy in, exit out |
| Volume | The bar slides in from the right edge, over the rail. The level follows each wheel click with a spring (fast clicks glide). It slides out after 1.5 s. | snappy / exit |
| Climate change | The card slides in from its edge; changed values roll. | snappy |
| Overlay replaced | The old one leaves (exit) while the new one arrives (smooth). Updates to the same overlay animate in place and never re-enter. | |
| Track change | The artwork crossfades with scale 0.98 to 1. Title and artist slide 24 px in the skip direction and crossfade. Card tint 900 ms, glow 1.5 s. | smooth |
| Play / pause | The icon morphs (crossfade, scale 0.8 to 1). On Media, the artwork shrinks to 0.92 while paused and grows back on play (iOS Music). | bouncy (parked), smooth (moving) |
| Home to Media | The artwork flies from the music card into the Now Playing artwork (shared element). Moving: crossfade. | gentle |
| Slow value changes | Changed digits roll up (increase) or down (decrease) and crossfade; unchanged digits stay still. Fixed-width figures, so nothing shifts. | smooth |
| Stale data | The value greys over 300 ms; fresh data restores it the same way. | 300 ms colour |
| Lists and grids | 1:1 drag, iOS deceleration (velocity × 0.998 per ms, a decay constant of about 2.0 per second), and iOS rubber-band at the edges (offset = (1 − 1 / (x × 0.55 / d + 1)) × d, where d is the viewport size) springing back on release. | release spring back |
| Launch an app (Apps page) | The app window zooms up from its tile (`ActivityOptions.makeScaleUpAnimation` with the tile bounds). | system |
| Back to Home from an app | Our content settles in: scale 1.03 to 1 and alpha 0.6 to 1, parked only; moving, alpha only. Never the Waze panel. | smooth |
| Boot, first frame | The rail, the info column and the music card settle in with a 30 ms stagger, parked only, once per boot. | smooth |

## Implementation rules (Compose)

- **Tokens live in one place** (`ui/motion/Motion.kt`), read through a composition local that already applies the driving and reduce-motion rules. No raw `spring(...)`, `tween(...)` or easing literals elsewhere; a rules test enforces this, with an allow-list for colour crossfades and the glow.
- **Interruptible APIs only:** `Animatable`, `animate*AsState` with a spring, `updateTransition`, `AnimatedContent`/`AnimatedVisibility` with spring specs. No `tween` for movement, because tweens lose velocity when retargeted.
- **Draw-phase reads:** animated values are read inside `Modifier.graphicsLayer { }`, `Modifier.offset { }` or `drawBehind { }` lambdas, so a running animation doesn't recompose. Never animate width, height, padding or font size per frame. No `animateContentSize` on anything that is always on screen.
- **No per-frame allocation:** remember `Animatable`s and specs; no new lambdas, brushes or paths per frame.
- **The Waze panel never animates.** It hosts an ActivityView (a separate surface). It is never inside an animated `graphicsLayer`, never faded, scaled or moved, and its reported rect never sees an intermediate value.
- **Press feedback is built into `Modifier.tap`** (one place, so every control gets it), with an opt-out for backdrops and touch-swallowing areas. It uses the interaction source, so it works with the existing knob focus and long press.
- **Shared elements** use `SharedTransitionLayout` around the page `AnimatedContent` (it is experimental in this Compose version, so opt in explicitly and keep it in one wrapper). Overlays use their own local layout for the call morph.
- **Scrolling:** a custom fling behavior for the iOS deceleration, and a custom overscroll effect for the rubber band. If the lazy layouts can't take a custom overscroll effect at the pinned Compose version, bump the Compose BOM to the first version that supports it (and compileSdk if it requires one), only if every test stays green; otherwise turn the Android glow off and record why.

## Performance

- The panel refreshes at 47.35 Hz (measured on the unit, docs/PERFORMANCE.md): every frame is 21.1 ms, and that is the budget. Transitions move layers (transform and alpha), not layout.
- During a page change, call card, volume bar or track change, the page content recomposes a bounded number of times, not once per frame (tested with the existing RecomposeProbe).
- AOT: the install script compiles the app fully after install (`cmd package compile -m speed -f app.clahome`), so the first animation after boot isn't interpreted or JIT-compiled. It is undone with `cmd package compile --reset`.
- Device checks for the install stage (DEVICE-VERIFY): `dumpsys gfxinfo app.clahome framestats` during each catalogue moment: 90th percentile under 21 ms (the 21.1 ms budget) and under 5% janky frames.

## Verification

- Unit tests for the tokens (stiffness from response, the driving and reduce-motion mapping) and the rubber-band and decay formulas.
- A motion rules test: no `tween`, `spring` or easing literals outside the allow-list; no `LinearEasing` for movement; nothing inside the Waze panel's parents is animated.
- At rest, every Roborazzi golden is pixel-identical to main (v2), except rest states that change on purpose (list each one).
- **Recordings for the owner:** for each catalogue moment, parked and moving, a GIF of the real app (960×360, 30 fps, from the paused test clock) and a filmstrip PNG (frames at 0, 50, 100, 150, 200, 300, 450 and 600 ms). These go into the owner's design doc for sign-off.

## Implementation notes

Branch `motion/base-v2` builds the shared foundation on main (v2). It is the v3 branch's `motion/base` ported without the v3 styling. Each area builds its catalogue moments on top of it.

**Where things live.** All in `app/src/main/java/app/clahome/ui/motion/`:
- `Motion.kt`: the seven tokens (`Springs`), the thresholds, the distances, `MotionPolicy` and `LocalMotion`, the ready-made transitions, and the Animatable helpers. It also has `FRAME_NANOS`, one frame of the 47.35 Hz panel (21.1 ms).
- `Press.kt`: the press feedback behind `Modifier.tap`.
- `RollingText.kt`: the rolling digits. They use v2's system font with its tabular figures (`TextStyle.tabular()`); there is no D-DIN.
- `Scroll.kt`: the scroll physics.
- `SharedElements.kt`: the shared elements.
- `Layers.kt`: the draw-phase helpers.

`MotionRulesTest` scans `ui/` and fails on any of these outside `ui/motion/`:
- raw specs, easings, `Animatable(` or frame loops (the A4 drift loop in `BlobBackground` is the only allow-listed one);
- `animateContentSize` (banned everywhere);
- an animation call that takes Compose's default spec;
- anything animated in, around or at the call site of `WazePanel`.

**Policy.** `moving` comes from the lockouts' `DrivingState.moving`; unknown speed (`SpeedSource.NONE`) also counts as moving. `reduceMotion` is `ANIMATOR_DURATION_SCALE == 0`, read on the IO dispatcher and again on every resume. `animate` is `LocalAnimate`. The policy is a derived state, so a speed update never recomposes. The modes, strongest first:

| Mode | When | Effect |
| --- | --- | --- |
| tests | `LocalAnimate` is false | Everything snaps. |
| reduced | `reduceMotion` | Movement snaps. Alpha is a critically damped crossfade that settles in about 150 ms. |
| moving | Driving, or speed unknown | Damping is 1.0 and bouncy becomes smooth. No page or track shift; banners travel 40 px; the call card arrives from 1.03. No staggers, no shared elements. |
| parked | Otherwise | The full token set. |

Colour crossfades (`colorSpec`, the one tween) stay time-based in every mode except tests.

**Alerts.** Alerts fade with the press token, critically damped. Alpha reaches 0.9 at 124 ms, inside the 150 ms rule.

**The animator scale.** When the system animator scale is 0, Compose itself scales animation time to 0, so reduce-motion crossfades finish at once. That is within "at most 150 ms". Flings and the rubber band follow the finger, so they run with their own `MotionDurationScale` of 1.

**Press feedback.** It is built into `Modifier.tap` and scales everything after `tap` in the modifier chain. So every call site puts `tap` after the element's position (offset, weight, the passed-in modifier) and before its size, background, border and focus ring. The hit area is the unscaled node and never shrinks under the finger.
- The spring starts one panel frame ahead (`animateToLeading`), so the first frame after finger-down already shows the press. The press_play recording shows 0.96 at its first frame (33 ms).
- With reduce motion it dims to 80 % instead of scaling.
- Opt-outs (`pressFeedback = false`) are only these two:
  - the call card's dim, a full-area touch swallower;
  - the Home status line's touch area (`QuickControlsStatusLine`), which is invisible: it overhangs the status text and draws nothing.
- The buttons over the Waze map (expand, search) press-scale their own layer; the panel and its surface never do.

**Scrolling: decision "B".** Compose 1.7.8 (BOM 2025.03.01) gives `LazyColumn`, `LazyVerticalGrid` and `verticalScroll` no `overscrollEffect` parameter. The only control is `LocalOverscrollConfiguration`, which can tint the glow or turn it off. The parameter (and `LocalOverscrollFactory`) arrived in Compose 1.8, which needs compileSdk 35. The BOM stays where it is, because:
- the build machine has only the android-34 platform installed;
- the version catalogue pins compileSdk 34 on purpose (AndroidX's minCompileSdk, Kotlin 2.0.21 metadata limits).

What replaces it:
- The Android glow is off app-wide (`NoOverscrollGlow` at the root).
- `Modifier.rubberBand()` is a nested-scroll connection placed before the scrollable:
  - Past an edge, it moves the content by the iOS rubber band, in a clipped layer (no relayout).
  - Dragging back undoes the stretch first.
  - On release it springs back with the release token. A fling that hits an edge bounces with the velocity it had left.
  - It never swings past the edge: it is critically damped while moving or with reduce motion, and parked it stops at 0 instead of overshooting.
- `rememberIosFlingBehavior()` decays at 0.998 per ms (k = 2.002/s), so 3000 px/s travels about 1500 px.
- The foundation only provides these. Each list adopts them in its own area's work.

**Shared elements.** `SharedElementsLayout` wraps only the page `AnimatedContent`. The Waze panel stays a direct child of the root `Box`. `SharedElements.kt` is the one file that opts in to the experimental API. `Modifier.sharedArtwork(key)` and `Modifier.sharedSurface(key)` do nothing while moving, with reduce motion, in tests, or with no scope.

**Conversions (same behaviour, token specs).**
- The page fade is now `motion.fadeThrough()`: smooth in, exit out.
- The overlay fades are now `motion.alertFadeThrough()`; the route banner uses `motion.alertFadeIn()` / `motion.fadeOut()`.
- The song colours use `colorSpec`: card tint 900 ms (it was 1500), glow colours 1500 ms.
- The quick-controls switch uses the snappy token (it was a raw critically damped spring).

**Rest state.** Every Roborazzi golden is pixel-identical to main's (v2). None changed.

**Recordings.** Run `scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*MotionRecordings*' --console=plain`. It renders the real UI from `FakeServices` on a paused clock, parked and moving. For each moment it writes `app/build/outputs/motion/<moment>_<parked|moving>.gif` (960×360, 30 fps, looping) and `_strip.png`.
- Frames are drawn in software from the window, because `captureToImage` waits for a real frame.
- The GIF encoder is our own: the unit-test classpath has no `java.awt`.
- `press_play` is the first recording.
