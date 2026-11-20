# CLA Home: performance pass

What was checked at integration (2026-11-20), what was found, and what changed. Nothing here was measured on the
head unit: workflow agents have no device access. The last section lists the on-device measurements still to do.

## Summary

| Area | Result |
| --- | --- |
| Startup | No blocking work in `Application` or `HomeActivity.onCreate`. Services are lazy, constructors are cheap, all disk/Keystore/binder-heavy work is off the main thread or deferred past the first frame. |
| Per-frame work | The blob background and the visualiser redraw only (draw-phase state reads); nothing recomposes per frame. No per-frame allocations in either draw loop. |
| Recomposition | The Root and the pages no longer recompose on every speed change; pages recompose only when what they show changes. |
| Car log reader | One filtered `logcat` child process, blocking read on an IO thread, no polling, about 1 µs per line on the build host. |
| Memory | Album art capped at 600 px (≤ 1.4 MB), palette on a 96×96 sample, one 64×64 blob mask. |
| APK | 2.08 MB release APK (`classes.dex` 1.84 MB), ARM ABIs only, Tink/`security-crypto` removed. |
| R8 | Reflection targets framework classes only (not in the APK), so no extra keep rules are needed. The release build passes R8 and lint-vital. |
| Pausing | Animation, visualiser, tickers, weather refresh and connectivity callbacks all stop when Home isn't visible or the unit is in standby. |

## Startup (target: first Home frame < 1.5 s after activity start)

- `ClaHomeApp` only declares `val graph by lazy`. Processes started for a receiver or the service pay for what they touch.
- `HomeActivity.onCreate`: `graph.start()` only launches coroutines on `Dispatchers.Default`, and the module start hooks run there too. The delegate sets window flags. `setContent` composes Home.
- Service constructors (all areas) only create `MutableStateFlow`s and capture references. Derived flows are `by lazy` and start on first collection.
- Moved off the main thread or deferred during this pass:
  - The Spotify token store is built lazily and only on `Dispatchers.IO` (Keystore calls are binder calls).
  - Weather prefs and cache are read on IO in `WeatherProviderImpl.start`.
  - The Waze host's SharedPreferences are pre-loaded in `SystemModule.start` (`WazeHostImpl.warmUp`, background), so the first composition doesn't wait on a file read.
  - **The `ActivityView` is now created one main-loop turn after the panel view is created (`WazePanelView.embed` via `post`).** That puts its SurfaceView and virtual-display setup after Home's first frame. Before this it ran inside the first composition.
- The theme's window background is `#060608`, so there is no white flash while the first frame is prepared.
- The `CarCoreService` foreground start and the stock-launcher check run from the service, not from the activity. The check waits 6 s, so the boot-time flash of the stock `Launcher` (needed to start its `MainService`) never competes with Home's first frame.

## Rendering

### Background blobs (`ui/components/BlobBackground.kt`)

- API 28 has no `RenderEffect`, so there is no real blur. One 64×64 white radial-gradient alpha mask is rendered once, then drawn three times per frame, scaled up with bilinear filtering and tinted with `ColorFilter.tint(SrcIn)`. Per frame that is three textured quads.
- The phase is a `mutableFloatStateOf` advanced in a `withFrameNanos` loop and read only inside `onDrawBehind`, so frames invalidate draw only, never composition.
- The speed (`State<Int>`) is also read only in draw.
- The colour crossfade (`animateColorAsState`, 1.5 s) is read in the `drawWithCache` block. The tint `ColorFilter`s are rebuilt only while colours change.
- **Found and fixed:** the offsets were a `List<Pair<Float, Float>>` (10 allocations per frame, boxed floats). They are now written into one remembered `FloatArray(6)`. Tint filters were also created every frame; they are now cached.
- The loop runs inside `repeatOnLifecycle(STARTED)` and only while `!standby`, so it stops when Home is hidden or the screen is off.

### Visualiser bars (`VisualizerBars`)

- `levels` (`StateFlow<FloatArray>`, a fresh array per capture, ≤ 25 Hz) is collected into a `State` that only the draw block reads. A new audio frame redraws one canvas and recomposes nothing.
- **Found and fixed:** a gradient `Brush` was built every frame. It now lives in `drawWithCache` and is rebuilt only when the song colours or the size change.
- The speed energy factor is a `derivedStateOf` read in draw.

### Recomposition frequency

| Trigger | Before this pass | After |
| --- | --- | --- |
| Speed change (CAN 0x36, a few Hz while driving) | Root and the whole current page recomposed (they read `DrivingState`/`CarState`) | Draw-only (blobs, bars). `moving`/`night` are `derivedStateOf`, so Root/pages recompose only when those flip. Pages use the car state with speed, RPM and frame time stripped. |
| Identical CAN frames | (reducer) | The reducer emits only on change. `lastFrameAtMs` refreshes at most every 5 s. The fixture replay gives 151 state emissions for 7,557 lines. |
| Progress bar | n/a | 2 Hz ticker read in draw; it runs only while playing, during a call or on the Phone page, and only while STARTED. |
| "Continued from iPhone" | n/a | `derivedStateOf` over the ticker: recomposes twice (on and off), not every tick. |
| Clock | n/a | Minute-aligned ticker (one recomposition a minute), only while STARTED. |

**Found and fixed:** the clock and progress tickers (`rememberWallTime`, `rememberTicker`) used to keep ticking while the activity was stopped, because composition coroutines don't stop on their own. They now run inside `repeatOnLifecycle(STARTED)`.

## Car data: the logcat reader (`car/logcat/LogcatReader.kt`, `car/CarLogPipeline.kt`)

- One child process:

  ```
  /system/bin/logcat -b main -v time -s listenlogread:D com.touchus.benchilauncher.MainService:D driverlog_canbox:D com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:D
  ```

  The tag filter is applied by logd, so we never see the noisy `driverlog`/`MCUParse` lines, nor the duplicate `CanboxParse` copy of every frame. `-b main` was added in this pass; the stock launcher logs only there.
- Start-up seeds state from a `-t 600` dump, then follows with `-T 1`. The first replayed line is skipped if it duplicates the seed. Seeded lines update state but never produce key events or start calls.
- Reading is a blocking `readLine()` on one `Dispatchers.IO` thread, so nothing runs while there is no output. Cancelling the collector destroys the process, which unblocks the read.
- If logcat dies, the reader restarts with backoff 1, 2, 4 … 30 s. Restarts and errors show in `SourceHealth` (Apps → Settings → About and diagnostics).
- Parsing uses no regex on the hot path: a fixed-offset header parse, `indexOf` for frames, a hand-written hex decoder, and the stock driver's checksum.
- **Measured on the build host (JVM):** replaying all three fixtures (7,557 lines, including lines the device filter would drop) through parser, decoder, reducer and call tracker takes 7.5 ms, about 1 µs per line.
  - On the car the filtered stream is about 4–5 lines/s: the 320 s raw capture has about 1,400 lines in the filtered tags.
  - Even at 20× slower on the MT6771, that is well under 0.1 % of one core.
- Health is updated at most once a second. A 5 s watchdog marks the source stale and expires a call that never got its end line.

## Media

- Session callbacks run on the main looper. They are tiny and only rebuild an immutable `MediaState`.
- Art decoding work (scale to ≤ 600 px, Palette on a 96×96 area, `prepareToDraw`) runs on `Dispatchers.Default`, once per track. It is cached by package+title+artist+album.
- Queue thumbnails are scaled to 96 px.
- Transport commands run on a serial `IO` dispatcher (binder calls). When no session exists, they fall back to `AudioManager.dispatchMediaKeyEvent`.
- Visualizer:
  - Created on its own `HandlerThread`, so FFT callbacks never touch the main thread.
  - Capture size ≤ 512, rate ≤ 25 Hz (devices cap at `getMaxCaptureRate`, usually 20 Hz).
  - Exists only while a visualiser is on screen AND Home is visible AND not in standby. Otherwise it is released.
  - The synthetic fallback runs at 25 fps under the same conditions.

## Network

- Weather: one Open-Meteo request per 30 min, only while Home is visible and awake. It is cached across restarts and served stale when offline.
- Spotify handoff:
  - Runs only on triggers (network validated, iPhone USB, BT connect) and never polls.
  - Runs are serialised, BOOT runs once per process, automatic triggers are limited to one per 60 s, and a 429 backs off until Retry-After.

## Bitmaps

| Bitmap | Size |
| --- | --- |
| Album art | ≤ 600×600 ARGB (≤ 1.4 MB), one at a time (the previous one is dropped on track change) |
| Queue art | ≤ 96×96 each, at most 4 |
| Blob mask | 64×64 (16 KB), created once per composition |
| Icons | Vectors (no bitmaps). The notification icon is a vector drawable. |

## APK size and R8

- Release APK: **2,081,308 bytes** (`ClaHome-release.apk`, platform-signed, v3). `classes.dex` is 1.84 MB; `resources.arsc` is 119 KB.
- Removed during integration:
  - `androidx.security:security-crypto`, plus its transitive Tink, which is the largest single library. It is deprecated as a whole in 1.1.0. Tokens now use an Android Keystore AES-256-GCM wrapper.
  - x86/x86_64 copies of the only native library (`libandroidx.graphics.path.so`), via `abiFilters arm64-v8a, armeabi-v7a`.
- `isMinifyEnabled` and `isShrinkResources` are on; R8 runs in full mode (AGP 8.7 default).
- Keep rules (`app/proguard-rules.pro`):
  - `ActivityView`, `ActivityView.startActivity/release` and `ActivityOptions.setLaunchWindowingMode` are reached by reflection, but they are framework classes. They are not in our APK, so R8 never sees or strips them. No rule needed (verified: the release build runs and passes lint-vital).
  - Our own classes reached by name are manifest components, which are kept automatically. Nothing else uses `Class.forName` on our package.
  - kotlinx.serialization models are kept by the existing `@Serializable` rules: `SpotifyModels`, `OpenMeteo.*`, `KeystoreTokenStore.Stored`. All call sites use the generated `serializer()` directly, with no reflection lookup.

## Still to measure on the car (commands for the supervised deployment step)

```sh
export ANDROID_SERIAL=192.168.100.15:5678
adb shell am start -W -n app.clahome/.HomeActivity          # TotalTime: first frame, target < 1500 ms
adb shell dumpsys gfxinfo app.clahome reset; sleep 30; adb shell dumpsys gfxinfo app.clahome   # janky frames, 90th/99th pct
adb shell top -n 1 -p $(adb shell pidof app.clahome)        # CPU while parked on Home with music playing
adb shell dumpsys meminfo app.clahome                       # PSS (expect < 100 MB)
```

Things to watch:
- Whether the `Visualizer` returns real data or silence on this unit's audio path. Diagnostics show `real` or `synthetic`.
- How long the stock `Launcher` flash lasts at boot.
- GPU time for the three scaled blobs at 1920×720 on the Mali-G72. It should be far below the 2 ms budget, but it hasn't been measured.
