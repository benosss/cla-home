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

- If `local.properties` is missing in a worktree, create it with `sdk.dir=/Users/bhavish/Library/Android/sdk` (git-ignored).
- Pinned: Gradle 8.10.2, AGP 8.7.3, Kotlin 2.0.21 (Compose compiler plugin 2.0.21), Compose BOM 2025.03.01 (Compose 1.7.8), compileSdk 34, build-tools 34.0.0, minSdk = targetSdk = 28, JVM target 17. The catalogue header explains why these can't be bumped casually (compileSdk 34 and Kotlin 2.0 metadata limits).
- All dependencies are already declared: Compose (ui, foundation, animation, tooling), activity-compose, lifecycle (runtime, viewmodel, process, service, runtime-compose), coroutines, kotlinx-serialization-json, palette, OkHttp; tests get JUnit 4, coroutines-test, MockWebServer, Robolectric, Roborazzi and compose ui-test-junit4. There is no Material library on purpose: the design is fully custom. `security-crypto` was dropped at integration: it is deprecated as a whole in 1.1.0 and pulls in Tink; Spotify tokens use a small Android Keystore AES-256-GCM wrapper instead (`media/spotify/TokenStore.kt`).
- **JVM tests run on the head unit's screen by default**: `robolectric.properties` sets SDK 28 and `w1280dp-h480dp-land-hdpi` (1920×720 px, density 240). Native graphics are on for every test. Screenshot tests use `@RunWith(RobolectricTestRunner::class)`, `createComposeRule()` and `captureRoboImage("src/test/screenshots/<area>/<name>.png")`; plain `testDebugUnitTest` runs them without writing images. See `app/src/test/java/app/clahome/core/ScreenshotHarnessTest.kt`.
- `BuildConfig.SPOTIFY_CLIENT_ID` is read at configuration time from `~/.config/cla-home/spotify_client_id` (trimmed, `""` if missing). Never log it.
- Release: R8 with `proguard-rules.pro`; then `signReleaseWithPlatformKey` (runs after `assembleRelease`) zipaligns, signs with `apksigner` using `~/.config/cla-home/keys/platform.{pk8,x509.pem}` (v2 + v3) and fails unless the only signer's SHA-1 is `27196e386b875e76adf700e7ea84e4c6eee33dfa`. Debug uses the normal debug key.

## 3. How the app is wired

```
ClaHomeApp ── graph: AppGraph (lazy) ── implements core.AppServices
                 │  every service = lazy { <Area>Module.factory(graph) }
                 │  start(): core wiring + CarModule/MediaModule/SystemModule.start(graph)
HomeActivity ── graph.start(); SystemModule.homeActivityDelegate(graph); setContent { UiModule.Root(graph) }
CarCoreService ─ graph.start()        (whichever runs first; start() is idempotent)
```

- **Module factories** (`CarModule`, `MediaModule`, `SystemModule`, `UiModule`) are `object`s with one function per contract, each taking `AppServices`. They currently return stubs (private classes at the bottom of each file). Builders replace the internals and keep the signatures. Put real classes in your own package next to the module file.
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
| `AppServices`, `AppEnvironment`, `Clock`, `AppDispatchers` | integrator | The graph, process scope, monotonic clock, dispatchers. |
| `CarState` (+ `Doors`, `Lights`, `Gear`, `Tpms`, `Climate`, `Radar`), `SourceHealth`, `CarDataSource { state; health }` | car | Decoded CAN data. Numbers are null until reported; `lastFrameAtMs == null` means no data yet (refreshed on change or every 5 s, not per frame). RHD: front **right** = driver. `tpmsSupported` false while all sensors read the fixed 260. `espOff`/`sport` (CAN 0x37) are null when the car doesn't report them. `gear` is UNKNOWN on this car (its CAN box never reports P), R while reversing. One `CarDataSource` per source (logcat now, data bridge later). |
| `InputKey`, `ButtonState`, `InputEvent(key, btnState, atMs, raw)`, `InputSource { events }` | car | Raw wheel/knob events from the stock launcher's decoded `onHandleIdriver` lines (tag `com.touchus.benchilauncher.MainService`, prefix `listenlogread`): knob turns as BTN_DOWN, other keys once as BTN_UP, volume both. Raw 0x02 frames are not used for input (that would double every key). Lines replayed at start-up never produce events. The duplicated DPAD/BACK KeyEvents are swallowed by the HomeActivity delegate while the log source is healthy. |
| `UiAction` (NextTrack, PrevTrack, PlayPause, FocusPrev, FocusNext, Activate, RailPrev, RailNext, ScrollUp, ScrollDown, Back, Home), `InputContext(page, callActive, homeVisible)`, `InputRouter { actions; context }` | car | Page- and call-aware mapping per SPEC §4 (knob turn on Home = track skip, max 1 per 500 ms; Answer/Hang-up = next/previous only without a call). The context hook is `context`, derived from `navigator.page`, `calls.state` and `homeVisible`. |
| `CallState` (Idle, Ringing, Dialing, Active), `CallLogEntry`, `CallSource { state; recent; connectedPhone; answer(); hangUp() }` | car | From the BT analyzer log lines (`ID`/`IR`/`IC`/`IG`/`IF`/`IA`/`IB`/`MG`, phonebook `PB` for names, `MX0` hexstring for the phone name). `recent` is in memory for this trip. `answer()/hangUp()` send the stock BluetoothService's `com.unibroad.voiceassistant.analyticCmd` broadcast (cmd 1015). |
| `DrivingState(speedKmh, moving, night, speedSource)`, `DrivingStateProvider` | car | moving = speed > 5 km/h (CAN 0x35, GPS fallback); night = low beam. |
| `StockLauncher { changeMenu(StockMenu); ensureRunning(); openOriginalScreen(); open360(view); close360(); closeScreen(); openPhone(); openBtMusic(); openSettings() }`, `StockMenu`, `CameraView` | car | `com.unibroad.menu.changeMenu` broadcasts with extra `pos`, package-targeted. `MainService` is not exported and only the stock `Launcher` activity starts it, so `ensureRunning()` starts that activity once when the CAN log is silent, waits for frames, then returns to our HOME (rate-limited to once per 10 min). `CarCoreService` calls it 6 s after start and then once a minute. |
| `StockEvent` (Wake, Standby, Zlink), `StockStatus`, `StockEventSource { events; status; onBroadcast(intent) }` | car | MCU ACC on/off and ZLink status. **Untrusted input.** See section 6. |
| `MediaState`, `MediaColors(c1, c2)`, `QueueItem`, `RepeatMode`, `MediaRepository { state; next(); previous(); playPause(); seekTo(); openApp(); toggleShuffle(); cycleRepeat(); toggleLike() }` | media | `state == null` means nothing playing (empty state). Colours arrive contrast-safe. `positionAt(now)` extrapolates progress. `handoffNoticeUntilMs` drives "Continued from iPhone". Commands are main-thread safe and fire-and-forget. |
| `VisualizerSource { levels (64 bands, 0..1); mode REAL/SYNTHETIC/OFF; start(); stop() }` | media | A fresh `FloatArray` per frame; never mutate it. The UI calls start/stop with visibility; the source releases the `Visualizer` when stopped. Home shows 40 bars (UI downsamples). |
| `SpotifyHandoff { status; isSignedIn; isConfigured; trigger(reason); signInIntent(context); signOut() }`, `HandoffReason`, `HandoffStatus` | media | Web API + PKCE. `trigger` is safe to call repeatedly. Status texts never contain tokens. |
| `ConnectivityState(kind, generation, bars, phoneName, internet)`, `ConnectivityProvider` | system | The time card's status row. `phoneName` can come from `calls.connectedPhone`. |
| `WeatherState`, `WeatherCondition`, `WeatherProvider { state; refresh() }` | system | Open-Meteo by location, 30 min cache, offline-safe. The UI prefers CAN outside temp. |
| `WazeHost { strategy; diagnostics; setPreferredStrategy(); createPanelView(context): View; setPanelBounds(rectPx?); openFullScreen() }`, `WazeStrategy`, `WazeDiagnostics` | system | ActivityView → freeform → tile, selectable at runtime; log which one worked. `setPanelBounds(null)` = panel not on screen. |
| `NextTurn`, `Maneuver`, `NextTurnSource { nextTurn }` | system | Waze notification via `WazeNotificationListener`; null when not navigating. |
| `HomeActivityDelegate` (lifecycle observer + `onActivityCreated`, `onNewIntent`, `onWindowFocusChanged`, `dispatchKeyEvent`) | system | Everything HomeActivity does besides showing the UI: window flags, keep screen on, swallowing duplicated stock KeyEvents, HOME re-press → `navigator.navigate(HOME)`. |
| `Page` (HOME, MEDIA, PHONE, CAR, APPS, SETTINGS, SPOTIFY_SIGN_IN), `Navigator { page; navigate(); back() }` | UI | `Page.rail` = the five rail pages in order. |
| `UiModule.Root(graph)` | UI | HomeActivity's entire content, including overlays (`graph.overlays.visible`). |
| `OverlayEvent`, `OverlayPriority`, `OverlayQueueState`, `OverlayQueue` | integrator (implemented, tested) | See section 5. |
| `Packages`, `Samples` | integrator | Package names on the unit; realistic sample states for previews and tests. |

## 5. Overlay queue (implemented in core)

`graph.overlays` is the single arbiter for every page. Producers post; the UI renders `overlays.visible` (or `overlays.state` for diagnostics).

- Priority: `SAFETY_ALERT` > `CALL` > `WARNING` > `FEEDBACK`. Reverse is above all of them but is a hardware layer: it (and the original car screen) only **suppresses** the queue. While suppressed nothing is visible, events keep queueing and timeouts keep running.
- One overlay visible at a time. A higher priority preempts; the preempted one waits and comes back if still active.
- Within a priority, first come first shown, except `FEEDBACK`, where the latest update wins (volume while the climate card is up shows volume).
- Posting the same `key` again updates in place and restarts its timeout. Feedback times out on its own: climate 4 s, volume 1.5 s after the last post, even while waiting.
- `dismiss(key)` only works for dismissible events (warnings). A dismissed key ignores further posts until the producer calls `resolve(key)`, so a dismissed "low tyre" doesn't come back every frame. The Home car card stays amber from `CarState`, not from the queue.
- `resolve(key)` removes the event and forgets any dismissal. Safety alerts and calls stay until resolved.
- Who posts: the car builder posts SafetyAlert (only while `driving.moving`), Warning, ClimateFeedback and VolumeFeedback (from `VOL_ADD`/`VOL_DES`/`MUTE` keys), from `CarModule.start`. AppGraph posts Call. The UI only calls `dismiss`.
- Layout rules from DESIGN.md still apply: overlays never cover or dim the Waze panel.

## 6. Security notes for builders

- `StockEventsReceiver` is exported (the stock senders broadcast implicitly), so any app can send those actions. Treat every extra as untrusted: accept only the known actions, read only string extras (bounded length), never launch components, intents or packages named in extras, and keep effects benign (pause/resume, status text).
- Implicit broadcasts don't reach manifest receivers of a targetSdk ≥ 26 app (the stock launcher sends `wakeUp` with only `FLAG_INCLUDE_STOPPED_PACKAGES`). The car builder must also register a runtime receiver for these actions (e.g. from `CarModule.start` with the process scope, or in `CarCoreService`) and feed the same `onBroadcast`.
- No secrets in logs, crash output or diagnostics: never log tokens, the Spotify client id or key paths' contents. Tokens are encrypted at rest (security-crypto). HTTPS only, no custom trust managers. Sign-in WebView: JavaScript only on accounts.spotify.com, no file access, no `addJavascriptInterface`.
- Exported surface: `HomeActivity` (HOME) and `StockEventsReceiver`. Everything else is not exported. Adding an exported component or a permission needs a request (and a line in `docs/PERMISSIONS.md`).
