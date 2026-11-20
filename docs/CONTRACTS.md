# CLA Home: contracts and ownership

How the app is put together, who owns which files, and the shared interfaces every builder implements or consumes.
`docs/SPEC.md` and `docs/DESIGN.md` remain the source of truth for behaviour and visuals. This file covers structure only.

## 1. Ownership

Edit only the files your area owns. If you need something outside your area (a contract change, a dependency, a manifest entry, a keep rule), file a request in `docs/requests/<area>.md` (see `docs/requests/README.md`). The integrator applies it.

| Path | Owner |
| --- | --- |
| `app/src/main/java/app/clahome/ui/**` (`UiModule.kt` and everything UI) | UI builder |
| `app/src/main/java/app/clahome/car/**` (`CarModule.kt`, `StockEventsReceiver.kt`, decoders, log reader, input router, stock-launcher commands) | car builder |
| `app/src/main/java/app/clahome/media/**` (`MediaModule.kt`, `SpotifyAuthActivity.kt`, sessions, palette, visualiser, Spotify) | media builder |
| `app/src/main/java/app/clahome/system/**` (`SystemModule.kt`, `CarCoreService.kt`, `BootReceiver.kt`, `WazeNotificationListener.kt`, Waze host, connectivity, weather) and `deploy/**` | system builder |
| `app/src/test/java/app/clahome/<area>/**`, `app/src/test/screenshots/<area>/**` | that area's builder |
| New resource files named `<area>_*` under `app/src/main/res/` (e.g. `drawable/ui_ic_rail_home.xml`, `values/media_strings.xml`) | that area's builder |
| `app/src/main/java/app/clahome/core/**`, `AppGraph.kt`, `ClaHomeApp.kt`, `HomeActivity.kt` | integrator only |
| `AndroidManifest.xml`, existing `res/` files (theme, `strings.xml`, colours, launcher icon), `proguard-rules.pro` | integrator only |
| Build files: `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, `gradle.properties`, the Gradle wrapper, `app/src/test/resources/robolectric.properties` | integrator only |
| `docs/CONTRACTS.md`, `docs/PERMISSIONS.md`, `deploy/privapp-permissions-clahome.xml` (must match the manifest) | integrator only |
| `docs/car-data.md` (decoder byte maps, stock-launcher facts) | car builder |
| `docs/SEND-TO-CAR.md` (iPhone Shortcut setup, no secret) | system builder |
| `docs/SPEC.md`, `docs/DESIGN.md`, `docs/fixtures/**` | read-only (owner decisions and real car captures) |

## 2. Build and test

```sh
export ANDROID_HOME=/Users/bhavish/Library/Android/sdk
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-20.jdk/Contents/Home   # JDK 17-21, never Homebrew's JDK 27
./gradlew assembleDebug testDebugUnitTest      # every builder, before every commit
./gradlew lintDebug                            # must have no errors
./gradlew recordRoborazziDebug                 # (re)write screenshot goldens
./gradlew verifyRoborazziDebug                 # compare against committed goldens
./gradlew assembleRelease                      # R8 + platform signing -> app/build/outputs/apk/release/ClaHome-release.apk
```

- On the build machine (8 GB RAM, several agents) run every Gradle command through `scripts/gradle-locked.sh <tasks> --console=plain` instead of `./gradlew`: it takes a machine-wide lock and sets `JAVA_HOME` and `ANDROID_HOME`.

- If `local.properties` is missing in a worktree, create it with `sdk.dir=/Users/bhavish/Library/Android/sdk` (git-ignored).
- Pinned: Gradle 8.10.2, AGP 8.7.3, Kotlin 2.0.21 (Compose compiler plugin 2.0.21), Compose BOM 2025.03.01 (Compose 1.7.8), compileSdk 34, build-tools 34.0.0, minSdk = targetSdk = 28, JVM target 17. The catalogue header explains why these can't be bumped casually (compileSdk 34 and Kotlin 2.0 metadata limits).
- All dependencies are already declared: Compose (ui, foundation, animation, tooling), activity-compose, lifecycle (runtime, viewmodel, process, service, runtime-compose), coroutines, kotlinx-serialization-json, palette, OkHttp, zxing core (the Send-to-CLA setup QR); tests get JUnit 4, coroutines-test, MockWebServer, Robolectric, Roborazzi and compose ui-test-junit4. There is no Material library on purpose: the design is fully custom. `security-crypto` was dropped at integration: it is deprecated as a whole in 1.1.0 and pulls in Tink; Spotify tokens use a small Android Keystore AES-256-GCM wrapper instead (`media/spotify/TokenStore.kt`).
- **JVM tests run on the head unit's screen by default**: `robolectric.properties` sets SDK 28 and `w1280dp-h480dp-land-hdpi` (1920×720 px, density 240). Native graphics are on for every test. Screenshot tests use `@RunWith(RobolectricTestRunner::class)`, `createComposeRule()` and `captureRoboImage("src/test/screenshots/<area>/<name>.png")`; plain `testDebugUnitTest` runs them without writing images. See `app/src/test/java/app/clahome/core/ScreenshotHarnessTest.kt`.
- `BuildConfig.SPOTIFY_CLIENT_ID` is read at configuration time from `~/.config/cla-home/spotify_client_id` (trimmed, `""` if missing). Never log it.
- Release: R8 with `proguard-rules.pro`; then `signReleaseWithPlatformKey` (runs after `assembleRelease`) zipaligns, signs with `apksigner` using `~/.config/cla-home/keys/platform.{pk8,x509.pem}` (v2 + v3) and fails unless the only signer's SHA-1 is `27196e386b875e76adf700e7ea84e4c6eee33dfa`. Debug uses the normal debug key.

## 3. How the app is wired

```
ClaHomeApp ── graph: AppGraph (lazy) ── implements core.AppServices
                 │  every service = lazy { <Area>Module.factory(graph) }
                 │  start(): core wiring + CarModule/MediaModule/SystemModule.start(graph)
HomeActivity ── graph.start(); SystemModule.homeActivityDelegate(graph); setContent { UiModule.Root(graph) }
                 dispatchTouchEvent: while StockHooks.screenOff, the first touch wakes the screen and is consumed
CarCoreService ─ graph.start()        (whichever runs first; start() is idempotent)
```

- **Module factories** (`CarModule`, `MediaModule`, `SystemModule`, `UiModule`) are `object`s with one function per contract, each taking `AppServices`. Every factory returns the real implementation from its own package (for example `SystemModule.sendToCarRelay` returns `NtfySendToCarRelay`, `SystemModule.systemControls` returns `SystemControlsImpl`). Keep the signatures; put new classes in your own package next to the module file.
- **Construction rules**: services are created lazily, from any thread, on first access. Constructors must be cheap, side-effect free and thread-safe. They must not read a contract that reads them back (lazy recursion). Start work in `<Area>Module.start(graph)` (called once per process, off the main thread) or lazily when a flow gains subscribers (`stateIn(scope, WhileSubscribed(...))`).
- **Scopes**: `graph.env.scope` lives for the process (`SupervisorJob + Dispatchers.Default`, errors are logged). UI work uses the composition/lifecycle scopes. Anything visual (animation, visualiser, polling) pauses when `graph.homeVisible` is false or `stockEvents.status.standby` is true.
- **Time**: `graph.env.clock` (`Clock.nowMs()`, elapsedRealtime base) for every `...AtMs` / `...UntilMs` field. Wall-clock fields say `Wall` in their name.
- **Wiring AppGraph already does** in `start()` (don't duplicate it):
  - `carData.state` (reverse or original screen) → `overlays.setSuppressed`.
  - `calls.state` → posts/resolves `OverlayEvent.Call`.
  - `inputRouter.actions` NextTrack/PrevTrack/PlayPause → `media.next()/previous()/playPause()`, app-wide (works with Waze full screen). All other `UiAction`s are for the UI to collect while visible.
  - `homeVisible` follows HomeActivity `onStart`/`onStop`.

## 4. Contracts (package `app.clahome.core`)

All models are immutable (`data class`, read-only collections, `@Immutable`). All flows are `StateFlow` (current value) or `SharedFlow` (events, hot, no replay).

| Contract | Owner (implements) | Summary |
| --- | --- | --- |
| `AppServices`, `AppEnvironment`, `Clock`, `AppDispatchers` | integrator | The graph, process scope, monotonic clock, dispatchers. `systemControls` and `dataUsage` have inert default getters (`SystemControls.None`, `DataUsageProvider.Unavailable`) so test fakes compile unchanged; `AppGraph` overrides both. |
| `CarState` (+ `Doors`, `Lights`, `Gear`, `Tpms`, `Climate`, `Radar`), `SourceHealth`, `CarDataSource { state; health }` | car | Decoded CAN data. Numbers are null until reported; `lastFrameAtMs == null` means no data yet (refreshed on change or every 5 s, not per frame). `stale` = no live frame for 15 s, or the values only come from the start-up replay so far (the UI shows "No signal" and dims the values; stale speed never counts for `moving`); `Climate.on` false = climate off (shown as "Off"); `SourceHealth.framesPerSecond` for diagnostics. `Radar` levels are the stock units (ceil(raw/15), 0 closest, >= 7 nothing, idle 12). RHD: front **right** = driver. `tpmsSupported` false while all sensors read the fixed 260. `espOff`/`sport` (CAN 0x37) are null when the car doesn't report them. `gear` is UNKNOWN on this car (its CAN box never reports P), R while reversing. One `CarDataSource` per source (logcat now, data bridge later). |
| `InputKey`, `ButtonState`, `InputEvent(key, btnState, atMs, raw)`, `InputSource { events }` | car | Raw wheel/knob events from the stock launcher's decoded `onHandleIdriver` lines (tag `com.touchus.benchilauncher.MainService`, prefix `listenlogread`): knob turns as BTN_DOWN, other keys once as BTN_UP, volume both. Raw 0x02 frames are not used for input (that would double every key). Lines replayed at start-up (or after a logcat restart) never produce events. Only lines written by the system uid count (`logcat -v uid`, `LogOriginFilter`). The duplicated DPAD/BACK KeyEvents are swallowed by the HomeActivity delegate while the log source is healthy. |
| `UiAction` (NextTrack, PrevTrack, PlayPause, FocusPrev, FocusNext, Activate, RailPrev, RailNext, ScrollUp, ScrollDown, Back, Home), `InputContext(page, callActive, homeVisible, callCardShown)`, `InputRouter { actions; context }` | car | Page- and call-aware mapping per SPEC §4 (knob turn on Home = track skip, max 1 per 500 ms; Answer/Hang-up = next/previous only without a call). With the ringing/dialing call card over the music card (`callCardShown`), the knob on Home drives the card like on other pages (turn = move, push = press). The context hook is `context`, derived from `navigator.page`, `calls.state`, `homeVisible` and `overlays.visible`. |
| `CallState` (Idle, Ringing, Dialing, Active), `CallLogEntry`, `CallSource { state; recent; connectedPhone; answer(); hangUp() }` | car | From the BT analyzer log lines (`ID`/`IR`/`IC`/`IG`/`IF`/`IA`/`IB`/`MG`, phonebook `PB` for names, `MX0` hexstring for the phone name). `recent` is in memory for this trip. `answer()/hangUp()` send the stock BluetoothService's `com.unibroad.voiceassistant.analyticCmd` broadcast (cmd 1015). |
| `DrivingState(speedKmh, moving, night, speedSource)`, `DrivingStateProvider` | car | CAN speed fused with GPS (`SpeedFusion`): stale CAN speed never counts; GPS takes over, and also overrides a CAN speed that keeps reading 0 while GPS reports more than 10 km/h for 5 s; with no fresh source the lockouts keep their last state (fail closed). `moving` has hysteresis so stop-and-go traffic doesn't flip the lockouts: on above 5 km/h, off only after 3 s below 3 km/h (timer-driven, `MovingHysteresis`). night = low beam. |
| `StockLauncher { changeMenu(StockMenu); ensureRunning(); openOriginalScreen(); open360(view); close360(); closeScreen(); openPhone(); openBtMusic(); openSettings() }`, `StockMenu`, `CameraView` | car | `com.unibroad.menu.changeMenu` broadcasts with extra `pos`, package-targeted, run one at a time. The stock `ChangeMenuReceiver` drops every command until the stock `Launcher` activity has run in the current stock process, so a command first primes it when needed. Menus with a stock screen (phone, BT music, settings, instrument) bring the stock `Launcher` to the front 0.9 s later, because the stock `MainService` injects KEYCODE_HOME (we are HOME) before opening them. `ensureRunning()` starts the stock `Launcher` once when no live CAN line has arrived for 10 s, waits for frames, then returns to our HOME: only while our Home is in front and the car is parked, at most once per 10 min, and never again in this process after 2 launches with no frames (then `StockHooks.stockServiceProblem` says so). `CarCoreService` calls it after a grace period and once a minute while the unit is awake, Home is in front and the car is parked. This is the one path for stock screens: the UI calls it, not `SystemControls`. |
| `StockHooks { isInjectedHomeExpected(); screenOff; wakeScreen(); stockServiceProblem }` | car (implemented by the car `StockLauncher`; consumers cast `graph.stockLauncher as? StockHooks`) | The stock launcher's side effects: the HOME delegate ignores a HOME intent while an injected KEYCODE_HOME is expected (G4; a deliberate Home from the UI or the knob is never undone), and `main_close_screen` must be undone by us (HomeActivity on touch; the car area on keys, calls, safety alerts and ACC on). While `screenOff`, the glow and the visualiser pause. `stockServiceProblem`: diagnostics text when the stock MainService seems down and the watchdog gave up. |
| `StockEvent` (Wake, Standby, Zlink), `StockStatus(standby, zlinkStatus, zlinkPhoneMode, restored)`, `StockEventSource { events; status; onBroadcast(intent) }` | car | MCU ACC on/off and ZLink status. The MCU actions are accepted only from senders holding `StockEvent.MCU_SENDER_PERMISSION` (the stock launcher); ZLink is untrusted input (section 6). After a process start `standby` is rebuilt without events from the log seed (and the value saved earlier this boot); `restored` says when that is done, and automatic actions that must not run in standby (the Spotify handoff) wait for it, briefly. |
| `MediaState`, `MediaColors(c1, c2, glow1, glow2)`, `QueueItem`, `RepeatMode`, `MediaRepository { state; next(); previous(); playPause(); seekTo(); openApp(); toggleShuffle(); cycleRepeat(); toggleLike() }` | media | `state == null` means nothing playing (empty state). Covers Android media sessions and Bluetooth audio from the phone through the stock BT module (`appPackage == Packages.BT_AUDIO`, a pseudo package: `durationMs` 0, transport through the stock `MusicControlReceiver`, `openApp(BT_AUDIO)` opens the stock BT music screen). Colours arrive contrast-safe: `c1`/`c2` (card tint, visualiser) darkened against the music card's opaque base; `glow1`/`glow2` (background glow) keep the hue at a visible brightness (they default to `c1`/`c2`). `positionAt(now)` extrapolates progress. `handoffNoticeUntilMs` drives "Continued from iPhone". Commands are main-thread safe and fire-and-forget. |
| `MediaMotion { glowAlpha(); visualizerEnergy(); phaseRatePerSec(); amplitude(); MAX_GLOW; NIGHT_GLOW }` | core (pure formulas; media clamps colours against them, the UI animates with them) | DESIGN's motion formulas within REQUIREMENTS A3/A11: glow 0.273 parked to 0.39 (owner's 39 % cap, 2026-11-21), 0.15 at night; never stops (A4). |
| `VisualizerSource { levels (64 bands, 0..1); mode REAL/SYNTHETIC/OFF; start(); stop() }` | media | A fresh `FloatArray` per frame; never mutate it. The UI calls start/stop with visibility; the source releases the `Visualizer` when stopped. Home shows 40 bars (UI downsamples). |
| `SpotifyHandoff { status; isSignedIn; isConfigured; trigger(reason); signInIntent(context); signOut(); connectDevices(); pinDevice(id) }`, `HandoffReason` (incl. `CAR_WAKE`, `SCREEN_ON`), `HandoffStatus`, `ConnectDevice` | media | Web API + PKCE. `trigger` is safe to call repeatedly (a scheduler collapses bursts and backs off). Status texts never contain tokens. `connectDevices()` (suspend, IO inside) and `pinDevice(id or null)` back the Spotify page's "This car in Spotify Connect" picker; defaults are empty / no-op for fakes. |
| `ConnectivityState(kind, generation, bars, phoneName, internet)`, `ConnectivityProvider` | system | The time card's status row. `phoneName` can come from `calls.connectedPhone`. |
| `WeatherState`, `WeatherCondition`, `WeatherProvider { state; refresh() }` | system | Open-Meteo by location, 30 min cache, offline-safe. The UI prefers CAN outside temp. |
| `WazeHost { strategy; diagnostics; setPreferredStrategy(); createPanelView(context): View; setPanelBounds(rectPx?); openFullScreen(); setNightMode(night) }`, `WazeStrategy`, `WazeDiagnostics` | system | ActivityView → freeform → tile, selectable at runtime; log which one worked. An ActivityView start counts only once Waze is seen on our display (activity stacks), else the strategy fails over. `openFullScreen()` moves Waze to the main display without releasing the panel; the panel takes it back when shown. `setPanelBounds(null)` = panel not on screen. `createPanelView` returns at once (the strategy is picked on the next main-loop turn). |
| `NextTurn`, `Maneuver`, `NextTurnSource { nextTurn }` | system | Waze notification via `WazeNotificationListener`; null when not navigating. |
| `HomeActivityDelegate` (lifecycle observer + `onActivityCreated`, `onNewIntent`, `onWindowFocusChanged`, `dispatchKeyEvent`) | system | Everything HomeActivity does besides showing the UI: window flags, keep screen on, swallowing duplicated stock KeyEvents, HOME re-press → `navigator.navigate(HOME)` unless `StockHooks.isInjectedHomeExpected()` (G4). |
| `SendToCarRelay { status; lastRoute; publishUrl() }`, `RelayState`, `RelayStatus`, `SharedRoute` | system | The ntfy.sh "Send to CLA" relay (C6). `publishUrl()` is SECRET (contains the topic): cheap, null when disabled, drawn only as the Settings QR. `lastRoute.receivedAtMs` is on `env.clock`; the UI shows "Route from iPhone" for 4 s, and the relay's own toast shows only while Home is not in front. `lastError` never contains the topic. |
| `SystemControls { openStockScreen(menu); openSoundSettings(); screenOff(); isCarPlayAvailable(); openCarPlay() }` | system (`AppServices.systemControls`, inert `SystemControls.None` default for fakes) | CarPlay (ZLink) only on a tap, with an unrequested auto-launch right after a phone connects sent back behind Home (B12). `openStockScreen`/`screenOff` defer to the car `StockLauncher` when it implements `StockHooks` (it does in the app), so nothing is done twice. |
| `DataUsage`, `DataUsageProvider { state; refresh(); setMonthlyLimit(bytes) }` | system (`AppServices.dataUsage`, `DataUsageProvider.Unavailable` default for fakes) | SIM data this month from NetworkStatsManager (H9). Reads only while collected (Settings), every 5 min; `warning` from 80 % of the allowance, `exceeded` at 100 %. |
| `Page` (HOME, MEDIA, PHONE, CAR, APPS, SETTINGS, SPOTIFY_SIGN_IN), `Navigator { page; navigate(); back() }` | UI | `Page.rail` = the five rail pages in order. |
| `UiModule.Root(graph)` | UI | HomeActivity's entire content, including overlays (`graph.overlays.visible`). Outside Home, `ui/overlay/OutsideOverlayWindow` (owned by `CarCoreService`) draws the safety banner and the volume pill over other apps. |
| `OverlayEvent`, `OverlayPriority`, `OverlayQueueState`, `OverlayQueue` | integrator (implemented, tested) | See section 5. |
| `Packages`, `Samples` | integrator | Package names on the unit (plus the pseudo package `Packages.BT_AUDIO` for the phone's Bluetooth audio through the stock BT module, never a real app); realistic sample states for previews and tests. |

## 5. Overlay queue (implemented in core)

`graph.overlays` is the single arbiter for every page. Producers post; the UI renders `overlays.visible` (or `overlays.state` for diagnostics).

- Priority: `SAFETY_ALERT` > `CALL` > `WARNING` > `FEEDBACK`. Reverse is above all of them but is a hardware layer: it (and the original car screen) only **suppresses** the queue. While suppressed nothing is visible, events keep queueing and timeouts keep running.
- One overlay visible at a time. A higher priority preempts; the preempted one waits and comes back if still active.
- Within a priority, first come first shown, except `FEEDBACK`, where the latest update wins (volume while the climate card is up shows volume).
- Posting the same `key` again updates in place and restarts its timeout. Feedback times out on its own: climate 4 s, volume 1.5 s after the last post, even while waiting.
- `dismiss(key)` only works for dismissible events (warnings). A dismissed key ignores further posts until the producer calls `resolve(key)`, so a dismissed "low tyre" doesn't come back every frame. The Home car card stays amber from `CarState`, not from the queue.
- `resolve(key)` removes the event and forgets any dismissal. Safety alerts and calls stay until resolved.
- Who posts: the car area posts SafetyAlert (only while `driving.moving`), Warning (low tyre when TPMS is really fitted; lights left on when the driver's door opens while parked), ClimateFeedback (when a driver-set climate field changes; AUTO stepping the fan alone doesn't count) and VolumeFeedback (from `VOL_ADD`/`VOL_DES`/`MUTE` keys, mute mirrored from the stock launcher's rule), from `car/CarOverlayProducer.kt` started by `CarModule.start`. AppGraph posts Call. The UI only calls `dismiss`; the "Route from iPhone" banner (C6) is UI-local, not a queue event, and shows only while no overlay is visible.
- Layout rules from DESIGN.md still apply: overlays never cover or dim the Waze panel (the volume pill's owner-approved B8 exception excepted). An answered call is a compact, non-modal banner in the banner slot; only the ringing/dialing card dims and takes the knob.
- Outside HomeActivity (Waze or CarPlay full screen) the safety banner and the volume pill are drawn by `OutsideOverlayWindow`, a not-focusable, not-touchable system overlay window sized to the element. Calls there are the stock BT call window's (DEVICE-VERIFY).

## 6. Security notes for builders

- `StockEventsReceiver` (MCU ACC) is exported but requires `INTERNAL_SYSTEM_WINDOW` from the sender (only the system uid, i.e. the stock launcher, holds it); the runtime registration requires the same. `ZlinkEventsReceiver` is exported and unprotected (ZLink is a normal app): treat every extra as untrusted, accept only the known action, read only bounded string extras, never launch components, intents or packages named in extras, and keep effects benign and rate limited.
- The car log is input too: any app can log with the stock tags. Only lines whose `logcat -v uid` uid is the system uid count (`LogOriginFilter`).
- Implicit broadcasts don't reach manifest receivers of a targetSdk ≥ 26 app (the stock launcher sends `wakeUp` with only `FLAG_INCLUDE_STOPPED_PACKAGES`). The car builder must also register a runtime receiver for these actions (e.g. from `CarModule.start` with the process scope, or in `CarCoreService`) and feed the same `onBroadcast`.
- No secrets in logs, crash output or diagnostics: never log tokens, the Spotify client id or key paths' contents. Tokens are encrypted at rest (Android Keystore AES-256-GCM wrapper, `media/spotify/TokenStore.kt`). HTTPS only, no custom trust managers. Sign-in WebView: top-level pages only from accounts.spotify.com and challenge.spotify.com over HTTPS, no file/content access, no `addJavascriptInterface`, console output suppressed (`media/spotify/SignInPolicy.kt`).
- Build outputs: `app/build/outputs/mapping/release/` contains the ntfy topic as a plain string (R8's resource shrinker log). Treat it as secret; never share it.
- Exported surface: `HomeActivity` (HOME), `StockEventsReceiver` and `ZlinkEventsReceiver` (plus AndroidX `ProfileInstallReceiver`, DUMP-protected). Everything else is not exported; `ManifestPolicyTest` enforces it. Network security config: `res/xml/system_network_security_config.xml` (no cleartext, system CAs only). Adding an exported component or a permission needs a request (and a line in `docs/PERMISSIONS.md`).
