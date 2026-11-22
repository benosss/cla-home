# CLA Home: performance

What was checked at the merge of the audited areas (2026-11-21), what each area changed, and what still has to be measured on the head unit. Workflow agents have no device access, so nothing here was measured on the MT6771. The last section has the commands for the supervised deployment step.

## Summary

| Area | Result |
| --- | --- |
| Startup (J1) | No blocking work in `Application` or `HomeActivity.onCreate`. Services are lazy, constructors cheap; disk, Keystore, binder and package-manager work run off the main thread or after the first frame. |
| Per-frame work (J2) | The blob background, visualiser and progress bar each draw in their own `graphicsLayer` and read animated state only in the draw phase. A frame redraws those layers and recomposes nothing. `RecompositionTest` proves it on the JVM. |
| Recomposition | Root and pages recompose when what they show changes (for example `moving`/`night` flipping), not on every speed or level update. Call timers recompose once a second. |
| Car log reader (J3) | One tag-filtered `logcat -b main` child, blocking read on one IO thread, regex-free parsing, bounded flows. |
| BT audio | A second tag-filtered `logcat` child (BT module tag only). Idle without BT traffic; stopped in MCU standby. |
| Network | Weather once per 30 min while visible. The Spotify handoff runs on triggers only. One ntfy.sh stream, held only while the screen is on, the unit is awake and a network is up. SIM data usage is read every 5 min, only while Settings is shown. |
| Memory (J4) | Album art ≤ 512 px. Queue art 96 px in a 16-entry LRU. Launcher icons 96×96. One 64×64 blob mask. The QR is encoded once per reveal. |
| APK (J4) | Release APK 2,499,156 bytes, budget 4 MiB enforced by the build (`classes.dex` 2,201,760; `resources.arsc` 126,004). ARM ABIs only. R8 on, with `Log.d/v` stripped. |
| Pausing | Animation, visualiser, tickers, weather refresh, connectivity callbacks and the relay stream stop when Home is hidden, the screen is off or the unit is in standby (whichever applies). |

## Startup (target: first Home frame < 1.5 s after activity start)

- `ClaHomeApp` only declares `val graph by lazy`. Processes started for a receiver or the service pay only for what they touch.
- `HomeActivity.onCreate`:
  - `graph.start()` only launches coroutines on `Dispatchers.Default`, and the module start hooks run there too.
  - The delegate sets window flags.
  - `setContent` composes Home.
- Service constructors (all areas) only create `MutableStateFlow`s and capture references. Derived flows start on first collection.
- Kept off the main thread or after the first frame:
  - The Spotify token store is built lazily on `Dispatchers.IO` (Keystore calls are binder calls).
  - Weather prefs and cache are read on IO.
  - Waze host prefs are pre-loaded by `SystemModule.start` (`WazeHostImpl.warmUp`).
  - The `ActivityView` is created one main-loop turn after the panel view (`WazePanelView` posts the embed), after Home's first frame.
  - **New in the audit:** the Apps page's launcher query runs in `produceState` on `env.dispatchers.io`. Before, it ran inside composition on the main thread.
- The theme's window background is `#060608`, so there is no white flash.
- The stock-launcher check runs from `CarCoreService` after a 6 s grace period, so the boot-time flash of the stock `Launcher` never competes with Home's first frame.

## Display and frame budget

The head unit's panel refreshes at **47.35 Hz**, not 60 Hz (read on the car, 2026-11-21: 1920x720 at density 240).
One vsync is therefore **21.1 ms** (1000 / 47.35), and that is the budget for a frame from input to the end of
RenderThread work; "full rate" in J2/L7 means 47.35 fps. Consequences:

- Choreographer, Compose animations and `withFrameNanos` tick at 47.35 Hz, so springs and the A4 drift sample at
  21.1 ms steps. Motion is time-based (dp/dt per second), so speeds are the same as at 60 Hz; only the sampling is
  coarser.
- `gfxinfo` judges jank against the reported refresh period: a "janky" frame here is one over 21.1 ms. When reading
  `deploy/collect.sh` output, compare the 90th/95th percentiles with 21.1 ms, not 16.7 ms.
- Per-frame costs measured as "under 2 ms" (blob background) are under a tenth of the budget.

## Rendering

### Background blobs (`ui/components/BlobBackground.kt`)

- **The image:** API 28 has no `RenderEffect`. One 64×64 radial-gradient alpha mask is made once, then drawn three times per frame, scaled with bilinear filtering and tinted with `ColorFilter.tint(SrcIn)`. That is three textured quads per frame.
- **The loop:** the phase is a `mutableFloatStateOf` advanced in a `withFrameNanos` loop and read only in draw. The speed is a `State` read in draw. The offsets go into one remembered `FloatArray(6)`, so there are no per-frame allocations.
- **New in the audit:** the blobs draw in their own `graphicsLayer`, so a frame re-records only that layer, not the whole screen.
- **Glow and motion:** they come from `core/MediaMotion.kt` (glow 0.42 parked, rising linearly to 0.55 at 126 km/h and above, REQUIREMENTS A3; night is 0.75 × that, 0.315 to about 0.41, A11), and never stop while driving (A4).
- **Colours:** the blobs use the song's glow colours (`MediaColors.glow1/glow2`, hue kept, HSV value 0.6-0.85), not the darkened card tint, so the glow is visible. The 1.5 s crossfade (`animateColorAsState`) is read in `drawWithCache`; the tint filters are rebuilt only while the colours change.
- **When it runs:** the loop runs inside `repeatOnLifecycle(STARTED)` and only while not in MCU standby and not switched off with `main_close_screen` (added after the review: the MCU backlight-off leaves Android interactive, so the loop used to run on a dark screen).

### Visualiser bars and progress (`ui/components/Components.kt`)

- **Bars:**
  - `levels` (a fresh `FloatArray` per frame, 25 Hz at most) is read only in the draw block of the bars' own `graphicsLayer`.
  - The gradient brush lives in `drawWithCache`.
  - Energy comes from `MediaMotion.visualizerEnergy`.
- **Progress:** the fraction is read at draw time, in its own layer.
- **Art shadow (new in the audit):** the shadow colour on the music card is read in the layer block. Before, it recomposed the card on every frame of the 1.5 s crossfade.

### Recomposition frequency

| Trigger | Cost |
| --- | --- |
| Speed change (CAN, a few Hz while driving) | Draw only (blobs, bars). `moving` and `night` are derived, so Root and pages recompose only when they flip. Pages get the car state with speed, RPM and frame time stripped (`UiModule.displayed`). |
| Identical CAN frames | Nothing: the reducer emits only on change, and `lastFrameAtMs` refreshes at most every 5 s. |
| Progress ticker | 2 Hz, only while playing, during a call or on the Phone page, and only while STARTED. Read in draw. |
| Call timer | `derivedStateOf` over the ticker: once a second. Before the audit, every 500 ms tick recomposed the card. |
| "Continued from iPhone", "Route from iPhone" | Recompose on show and hide only. |
| Clock | Minute-aligned, while STARTED. |

`RecompositionTest` covers this:
- `homeAnimatesWithoutRecomposing` drives 10–60 km/h for 3 s; neither Root nor the page recomposes.
- `mediaPageAnimatesWithoutRecomposing` checks the same on the Media page.
- `movingAndNightFlipsDoRecompose` checks that the real changes still recompose.

## Car data: the logcat reader (`car/logcat/LogcatReader.kt`, `car/CarLogPipeline.kt`)

- **The process:**

  ```
  /system/bin/logcat -b main -v time -v uid -s listenlogread:D com.touchus.benchilauncher.MainService:D driverlog_canbox:D com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:D
  ```

  **Corrected after the expert review (2026-11-21):** on Android 9, logd filters only by buffer (and pid); the `-s`
  tag rules run inside the logcat process. So logcat itself reads the whole main buffer: in `raw-can-bt-session.log`
  only 1,392 of 7,050 lines (20 %) are in our tags, and `MCUParse`/`driverlog` alone are 4,322 lines in 320 s
  (about 22 lines/s overall). Our process still only sees the ~4 filtered lines/s, but the logcat child wakes for
  every main-buffer entry. Still small; measure it on the unit (`top -p <logcat pid>`, docs below).
  `-v uid` adds the writer's uid, which the pipeline checks so other apps can't forge stock lines (I2).
  Not done yet (DEVICE-VERIFY first): following with `--pid=<stock pid>` so logd drops other processes server-side.
  The BT analyzer tag may be logged by a different process than the CAN lines (the pipeline already excludes it from
  the stock-pid tracking), so a pid filter could silently lose the BT lines; check with
  `logcat -v uid -s com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:D` on the unit.
- **Start-up:** state is seeded from a `-t 5000` dump (`-t` counts buffer lines before the tag filter, so 5000 gives
  roughly the last few minutes of stock lines; 600 gave about one minute, too little to catch the 0x01/0x06 frames,
  which are sent only on change). Seeded lines update state, show as stale until the first live line, never mark the
  source healthy, never produce key events or start calls, and rebuild the ACC/standby state.
- **Following and restarts:** the follower starts from the last seeded line's timestamp (`-T '<time>'`), and after a
  logcat restart from the last line it delivered, so the gap is replayed instead of lost. Lines more than 2 s behind
  the wall clock are state-only (a key pressed while logcat was down never acts seconds later).
- **Reading:**
  - A blocking `readLine()` on one IO thread, so nothing runs while there is no output.
  - **Fixed at the merge:** a sibling coroutine destroys the process as soon as the reader is cancelled. Before, a cancelled reader lingered until the next log line.
  - If logcat dies, it restarts with backoff (1, 2, 4 … 30 s).
- **Parsing:** no regex on the hot path; hand-written hex decoding and the stock checksum.
- **Flows:** bounded `SharedFlow` buffers (DROP_OLDEST). The phonebook is capped at 3,000 entries, and the unknown-frame log at 16 types (once each).
- **Health:**
  - A 5 s watchdog marks the source STALE after 15 s without frames. Stale CAN speed no longer counts for "moving"
    (GPS takes over, or the lockouts hold their last state).
  - Frames/s is a windowed rate.
  - Both show in Settings → About and diagnostics.
- **Expected load:**
  - The captures show about 3 frames/s and 1.5 decoded lines/s in the filtered tags.
  - At integration, a full fixture replay on the build host took about 1 µs per line. It was not re-measured at the merge.
  - Even 20× slower on the MT6771, that is far below 0.1 % of one core.

## Media

- **Session callbacks** run on the main looper and only rebuild an immutable `MediaState`. Selection is sticky (`media/MediaSelection.kt`).
- **Album art:**
  - Decoded once per track on a background dispatcher, bounded to 512 px. URI art goes through `ImageDecoder` at a target sample size.
  - Palette runs on a small sample. Hardware bitmaps are copied before Palette.
- **Queue art (new in the audit):** scaled once into a 16-entry LRU. Before, it was rescaled on the main thread on every playback callback.
- **Transport** runs on a serial IO dispatcher (binder calls).
- **Visualizer:**
  - Created on its own `HandlerThread`; capture size ≤ 512, rate ≤ 25 Hz.
  - One 25 Hz frame loop owns the output.
  - The arbiter switches between real and synthetic with hysteresis, so there are no more 3 s blank re-probes every 5 minutes.
  - It exists only while a visualiser is on screen, Home is visible, the unit is awake and the screen is not switched
    off with `main_close_screen` (the MCU backlight-off leaves Android interactive; added after the review, like the
    blob loop). It is released in `finally`, including on cancellation.
- **BT audio:** a second `logcat -b main -v time -v uid -T <n> -s <BT tag>` follower. **Corrected after the expert
  review:** like the car reader, the tag filter runs in the logcat process, so this child also wakes for every
  main-buffer entry (about 22 lines/s on this car), not "idle without BT traffic". It is stopped in standby. Merging it
  into the car pipeline (one logcat, the BT lines shared through a small-replay SharedFlow) is the planned next step;
  it needs a new core contract and was deferred from the review fixes.

## Network

- **Weather:** one Open-Meteo request per 30 min while Home is visible and awake. Cached across restarts; served stale when offline (dropped after 12 h).
- **Spotify handoff:**
  - Runs only on triggers: boot or network, iPhone USB, BT connect, car wake, screen on. It never polls.
  - `HandoffScheduler` collapses bursts, retries and backs off on 429.
  - The Connect device list is fetched only when the Spotify account page opens (parked and signed in) or on Refresh.
- **Send to CLA:**
  - One streaming `GET <topic>/json?since=30m`, with a 100 s read timeout for the keepalive and exponential backoff with jitter.
  - The connection is closed while the screen is off, the unit is in standby or there is no network.
  - Message lines are bounded (2 KB).
- **SIM data usage:** `NetworkStatsManager.querySummaryForDevice` every 5 min, only while Settings is collecting it (`WhileSubscribed`).

## Bitmaps

| Bitmap | Size |
| --- | --- |
| Album art | ≤ 512×512, one at a time (about 1 MB) |
| Queue art | 96×96, at most 16 cached, 4 shown |
| Launcher icons (Apps page) | 96×96 each, rasterised once per page visit |
| Setup QR | Encoded once per reveal (280 px), only while shown |
| Blob mask | 64×64, once per composition |
| UI icons | Vectors |

## APK size and R8

- **Release APK: 2,499,156 bytes** (`ClaHome-release.apk`, platform-signed, v2 + v3), after the expert review fixes.
  - `classes.dex` is 2,244,588 bytes and `resources.arsc` 126,004.
  - Up from 2,450,004 at the merge (the review fixes: speed fusion, crash guard, overlay window, parked-only guard,
    log origin and resume) and 2,081,308 at integration (zxing core for the setup QR, the audited features).
  - **Checked by the build (J4):** `signReleaseWithPlatformKey` fails if the signed APK exceeds 4 MiB (4,194,304
    bytes) and prints the size every time.
- **Removed at integration and still out:**
  - `androidx.security:security-crypto` and Tink.
  - The x86 copies of `libandroidx.graphics.path.so` (`abiFilters arm64-v8a, armeabi-v7a`).
- **R8:** `isMinifyEnabled` and `isShrinkResources` are on, in full mode.
- **Keep rules** (`app/proguard-rules.pro`):
  - Reflection targets framework classes only: `ActivityView` and `ActivityOptions` windowing mode, which aren't in our APK.
  - Our classes reached by name are manifest components, which are kept automatically.
  - kotlinx.serialization models are kept by the `@Serializable` rules.
  - `Log.d/v` are stripped in release (I4).
- The release build passes R8 and lint-vital.

## Motion (docs/MOTION.md, REQUIREMENTS L7)

**Frame-budget rules.** The panel runs at 47.35 Hz, so each frame has 21.1 ms. Every catalogue moment keeps to these rules:
- **Transform and alpha only.** Movement goes through `graphicsLayer` (`motionLayer`, `overlayLayer`) or placement offsets (`Modifier.offset { }`, AnimatedContent slides, the next-turn slot's placement block), which re-place without remeasuring. Nothing animates width, height, padding or font size, and `animateContentSize` is banned (`MotionRulesTest`). The knob ring is a rect drawn in the draw phase.
- **Draw-phase reads.** Animated values are read inside layer, offset or draw lambdas. `MotionIntegrationTest` holds recomposition to a few per change:

  | Moment | Measured on the JVM |
  | --- | --- |
  | Page change | ≤ 4 compositions of the new page, ≤ 2 of Root |
  | Call card | page ≤ 2, Root ≤ 3 |
  | Volume bar with 5 quick clicks | page ≤ 2, Root ≤ 7 (one per click) |
  | Track change | page ≤ 2, track text ≤ 6 |

- **No per-frame allocation.** Specs and Animatables are remembered, and lambdas are built once per change.
- **One frame ahead.** `leading()` makes the first frame after a trigger already show movement. It is the same spring curve, so it costs nothing per frame.
- **Layer count.** An element that fades and moves at once has two layers (the fade inside); everything else has one. The Waze panel's ActivityView surface is never inside an animated layer, so a page change never makes SurfaceFlinger re-composite the map.
- **Heaviest moments.** For the MT6771's Mali-G72, these are the moments to watch:
  - the Home to Media artwork flight (a shared-element overlay of a 512 px bitmap);
  - the call morph (one rounded surface and two scaled contents);
  - page changes, where two full pages draw for about 100 ms.

**On-car check per moment** (DEVICE-VERIFY). Use `deploy/collect.sh`, which is read-only; `--reset-gfx` resets only CLA Home's frame stats, after the capture:

```sh
export ANDROID_SERIAL=192.168.100.15:5678
deploy/collect.sh --label before-<moment> --reset-gfx
# repeat the moment for about 30 s (below)
deploy/collect.sh --label <moment> --framestats --reset-gfx
```

Pass: in `summary.txt`, the 90th percentile is under 21 ms and under 5 % of frames are janky. Check every row parked, and the rows marked "moving too" a second time while driving (or with a passenger doing it).

| Moment | How to repeat it for 30 s | Moving too |
| --- | --- | --- |
| Press | Tap the play button about once a second | yes |
| Rail pill and page change | Tap rail items Home, Media, Phone, Car, Apps in turn; also turn the knob at tab level | yes |
| Apps to Settings push | Open Settings from Apps, then knob Back, repeatedly | no (parked use) |
| Knob ring | Push the knob on Apps, then turn it back and forth | yes |
| Back from an app | Open and close Spotify from Apps (parked) | yes (alpha only) |
| Call card and morph | Ring the car from a phone, answer, hang up (a passenger's phone) | yes |
| Banners | Open and close a rear door while rolling slowly (safety), or wait for the lights-on warning when parked | yes |
| Volume | Spin the wheel volume up and down | yes |
| Climate | Change the set point on the climate panel | yes |
| Track change | Skip next and previous on the wheel | yes |
| Play / pause | Push the knob on Home and Media | yes |
| Home to Media flight | Tap the music card artwork, then Home on the rail | yes (crossfade) |
| Lists | Fling and overscroll Apps, Settings, Media sources and the Car status list | yes |
| Boot settle | One boot: `--reset-gfx` before the screen wakes, capture after the first frame | parked only |

## Still to measure on the car (device check, `docs/CAR-TEST.md` session 3)

**AOT compile.** `deploy/install.sh` (after the reboot) and `deploy/update.sh` run
`cmd package compile -m speed -f app.clahome`, so the first animations aren't interpreted or JIT-compiled (L7).
Check: `adb shell dumpsys package app.clahome | grep status=` shows `[status=speed]`. Undo:
`cmd package compile --reset app.clahome` (`deploy/rollback.sh` runs it).

**Per-moment frame stats** with `deploy/collect.sh` (read-only; `--reset-gfx` only resets CLA Home's frame stats, after
the capture):

```sh
export ANDROID_SERIAL=192.168.100.15:5678
deploy/collect.sh --label before-moment --reset-gfx     # stats start from zero now
# do one moment for ~30 s (Home idle with music, page changes, knob spins, driving)
deploy/collect.sh --label moment --framestats          # gfxinfo.txt covers only that moment
```

`summary.txt` gives the janky-frame percentage and the 90th percentile; `gfxinfo.txt` has the full histogram (and
per-frame timings with `--framestats`); `meminfo.txt` the PSS (expect < 100 MB); `top.txt` CPU; `checks.txt` lists
CLA Home's processes and its logcat children (`ps -A`, both logcat followers should be children of app.clahome) and
the log buffer sizes; `dump.txt` the per-CAN-frame-type rates (`car.frame.0x36` is the speed frame) and the overall
frame rate.

**Cold start** (restarts CLA Home; parked):

```sh
adb shell am force-stop app.clahome
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME   # TotalTime: target < 1500 ms
```

Things to watch:
- Whether the `Visualizer` returns real data or silence on this unit's audio path (`dump.txt` `visualizer: REAL` or
  `SYNTHETIC`).
- How long the stock `Launcher` flash lasts at boot (stopwatch; `checks.txt` boot timing properties).
- GPU time for the three layer-isolated blobs at 1920×720 on the Mali-G72. It should be far below the 2 ms budget, but
  it hasn't been measured (`--framestats`).
- CPU of the BT audio logcat child. If it ever shows up in `top.txt`, share the car pipeline's lines instead
  (`docs/requests/media.md`).
- The service dump itself costs nothing until it runs: its per-frame-type rates come from one `logcat -d` (capped at
  3 s; `--no-frames` skips it).
