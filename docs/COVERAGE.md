# CLA Home: requirements coverage (merge of the audited areas, 2026-11-21)

Every ID in `docs/REQUIREMENTS.md`, with its status on `main` after the four audit branches (`audit/system`, `audit/car`, `audit/media`, `audit/ui`) were merged and the cross-area requests applied. The area agents' tables were the starting point. Each row was re-checked against the merged tree: the cross-area items (C6, H9, B12, B14, E6, G4, D6, A3) were finished at the merge.

Status values are the ones REQUIREMENTS defines: **DONE**, **PARTIAL**, **MISSING** and **DEVICE-STAGE**.

**DEVICE-VERIFY** in the notes means the code is complete, has a runtime fallback and is tested on the JVM, but behaviour on the real unit has not been observed. Workflow agents have no device access.

Paths are relative to `app/src/main/java/app/clahome/` unless they start with `app/`, `docs/` or `deploy/`. Tests are in `app/src/test/java/app/clahome/`. Screenshots are in `app/src/test/screenshots/ui/`.

**Verification on this tree:**
- `clean assembleDebug testDebugUnitTest lintDebug`: 325 JVM tests, 0 failures; lint reports no issues.
- `recordRoborazziDebug`: 38 goldens, every one viewed.
- `assembleRelease`: R8, then platform signing; signer SHA-1 `27196e386b875e76adf700e7ea84e4c6eee33dfa` verified by the build and again with `apksigner`.

**Summary:**

| Status | Count | IDs |
| --- | --- | --- |
| DONE | 76 | all of A, B, D, E, F, G and J; C1–C4, C6; H1–H6, H8, H9; I1–I4 |
| DEVICE-STAGE | 11 | C5, H7, I5, K1–K8 |
| PARTIAL | 0 | |
| MISSING | 0 | |

## A. Look and layout

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| A1 | DONE | `ui/theme/Tokens.kt` (bg #060608, card 0xDB111115, 8 % white border); every screenshot | |
| A2 | DONE | Metal accent only on the active rail tile, play button and progress fill (`ui/components/Components.kt`, `ui/theme/Tokens.kt` Ink); status colours via `ui/home/HomePage.kt` `attentionColor()` | The accent never follows the song. |
| A3 | DONE | `core/MediaMotion.kt:26` `glowAlpha` (0.245 parked to 0.35 from about 126 km/h, 0.15 at night) used by `ui/components/BlobBackground.kt` `BlobMotion.glow`; `media/ArtColors.kt` clamps the card tint against the worst case (33 % card over a 35 % glow, luminance ≤ 0.06). Tests: `UiRulesTest.blobMotionFollowsTheDesignFormulasWithinTheGlowCap`, `ArtColorsAndBandsTest.glowNeverExceeds35PercentAndRisesWithSpeed`, `brightColoursAreDarkenedUntilTheTintBehindTextIsDark` | Text is never tinted. The 35 % cap waits on the owner's visual comparison with the 42–60 % curve (REQUIREMENTS A3). DEVICE-VERIFY the look, day and night. |
| A4 | DONE | `BlobBackground.kt` `withFrameNanos` phase loop, rate, amplitude and glow from speed, runs while STARTED and not in standby, never gated on `moving`; `MediaMotion.phaseRatePerSec` > 0 always. Tests: `RecompositionTest.homeAnimatesWithoutRecomposing`, `ArtColorsAndBandsTest.motionNeverStopsAndGetsLivelierWithSpeed` | One formula set in `core/MediaMotion.kt`, shared by media and UI (merge). |
| A5 | DONE | `ui/UiModule.kt:421` `Rail`: 112 wide, 5 icon-only 80×80 items, clock on non-Home pages, content descriptions; `home.png`, `car.png` | |
| A6 | DONE | `ui/home/HomePage.kt` (time/weather card, car card, 560 px music card, Waze panel); the car card border and surface turn red/amber (`CarCard`, `ui/CarAttention.kt` `carStatus`); `home.png`, `home_door_open.png`, `home_warning_dismissed.png` | |
| A7 | DONE | `media/HandoffNotice.kt` starts the 4 s window when the car's Spotify session actually plays; `HomePage.kt` `showsHandoffNotice` (derivedStateOf); `home_handoff.png`; 3 `HandoffNotice` tests in `MediaSelectionTest` | |
| A8 | DONE | `HomePage.kt` prev/next 88, play 92, expand 80; Media heart 80; no shuffle/repeat on Home; secondary text 22–26 px | |
| A9 | DONE | `HomePage.kt`: the car's outside temperature, else the weather's; weather shows the condition label | |
| A10 | DONE | `ui/pages/CarPage.kt` `statusRows` flat read-only rows; "Trip time" replaces RPM on Home; climate card read-only (`ui/overlay/OverlayLayer.kt`) | |
| A11 | DONE | `Tokens.kt` `Ink.Night` (#E0E0E0, dimmed metal); art alpha 0.7 on Home and Media; glow ≤ 0.15; overlays use `ink.primary`; `home_night.png`, `media_night.png`, `car_closed_night.png`, `overlay_call_night.png` | Night = low beam (`car/DrivingStateProviderImpl.kt`). |
| A12 | DONE | Media sources and empty Home lock Spotify/YT Music while moving; Apps grid capped at 6 rows, non-driving full-screen tiles locked; **Waze and CarPlay open while moving** (owner decision 2026-11-21, applied at the merge: `UiModule.kt` CarPlay tile `fullScreen = false`); Phone `MAX_LIST_ROWS = 6`; seek and Spotify sign-in disabled; setup QR hidden while moving; Spotify Connect picker parked only. Tests: `UiInteractionTest.fullScreenAppsLockWhileMoving`, `emptyHomeLocksTheAppButtonsWhileMoving`, `carPlayOpensWhileMovingLikeWaze`; `media_moving.png`, `home_moving_empty.png`, `apps_moving.png`, `spotify_account_moving.png` | Moving uses hysteresis (H3). |
| A13 | DONE | `app/src/test/java/app/clahome/ui/ScreenshotTest.kt`: 37 UI goldens (Home ×8, Media ×5, Car ×4, Phone ×3, Apps ×2, Settings ×4, Spotify ×2, overlays ×9) plus the core harness, all viewed at the merge | New at the merge: `home_stale`, `car_stale`, `media_bluetooth`, `overlay_climate_off`, `settings_data_exceeded`. |
| A14 | DONE | `UiModule.kt:475` `WazePanel`: off Home the view is INVISIBLE and no frame is drawn, bounds re-sent on return. Tests: `UiInteractionTest.wazePanelIsHiddenOffHomeAndItsBoundsComeBack`, `hiddenWazePanelDrawsNothing` (pixel check) | DEVICE-VERIFY the real ActivityView/freeform window with the panel hidden. |

## B. Where each Mercedes feature lives

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| B1 | DONE | Media "Car radio" and Car "Original screen" → `stockLauncher.openOriginalScreen()` (`main_original`); `car/StockLauncherImpl.kt` primes the stock Launcher and guards the injected HOME; `UiInteractionTest.cameraViewsAndTheOriginalScreenOpenFromTheCarPage`, `StockLauncherTest` (10) | DEVICE-VERIFY the command timings. |
| B2 | DONE | Car page camera buttons → `open360` / `360qian` / `360left` / `360right` / `360back`; knob Back/star closes a 360 view we opened (`car/InputRouterImpl.kt:186` KeyEffect.CLOSE_CAMERA, never in reverse); auto-close above 20 km/h (`car/CarModule.kt:129`). Tests: `KeyPolicyTest.knobBackOrStarClosesA360ViewWeOpened` | At the merge the UI's duplicate close path was removed: the car key policy is the one owner. DEVICE-VERIFY whether open360 reports a REVERSE_360 layer. |
| B3 | DONE | `car/decode/CanFrameDecoder.kt` doors (front right = driver); `ui/components/CarOutline.kt` car from above with doors that swing out; safety alert while moving (`car/CarOverlayProducer.kt`). Tests: `CarLogPipelineTest.wheelDoorsSessionTracksTheDoors`, `DrivingAndCarRulesTest`; `car.png`, `home_door_open.png`, `overlay_safety.png` | |
| B4 | DONE | `car/CarStateReducer.kt`: TPMS supported only after 3 plausible reports in a row (1.2–4.5 bar, not all 260), then sticky; tyre stats hidden otherwise. Tests: `CarStateReducerTest`, `UiRulesTest.carStatusPill` | |
| B5 | DONE | Seatbelt (0x06), handbrake and lights (0x35) on the Car page, with alerts while moving; ESP/Sport rows only when reported (`CarPage.kt` `statusRows`) | 0x37 never appears in the captures, so ESP/Sport stay hidden. DEVICE-STAGE decode once 0x37 is seen on the car. |
| B6 | DONE | 0x35 range/odometer/outside temp; trip time and average speed from `car/decode/TripComputer.kt` (this CAN box reports neither); Home card and Car page grids; range 0 shows "—". Tests: `CarStateReducerTest`, `UiRulesTest.carPageGrids` | Fuel level is not on this CAN box at all (`docs/car-data.md`). DEVICE-VERIFY range with the engine running. |
| B7 | DONE | Climate on Home and the Car page, "Off" when the system is off (`ui/CarAttention.kt` `climateValue`, merge); climate overlay 4 s from the core queue, "Climate off" line. Tests: `CanFrameDecoderTest` (on/off), `UiRulesTest.climateOffShowsOff`; `overlay_climate.png`, `overlay_climate_off.png`, `home_stale.png` | |
| B8 | DONE | `OverlayLayer.kt` `VolumePill` at the right edge, 104 wide, 1.5 s; mute mirrored from the stock rule (`CarOverlayProducer.kt` MuteTracker); `overlay_volume.png` | Overlaps the map's right edge without dimming it: owner-approved exception (B8/G3, 2026-11-21). DEVICE-VERIFY the level when audio goes to the car's amp. |
| B9 | DONE | `ui/pages/PhonePage.kt` "Open phone" → `main_phone` (stock screen brought to the front); call card on every other page; last 6 calls. Tests: `UiInteractionTest.phonePageShowsTheCallInsteadOfTheCard`, `knobDrivesTheCallCardOnOtherPages` | DEVICE-VERIFY with a real call (no call in the captures). |
| B10 | DONE | `media/bt/BtAudioTracker.kt` + `BtAudioSource.kt` (stock BT module frames) → `MediaState` with `Packages.BT_AUDIO`; Media page Bluetooth row active, no times or seek thumb for BT (merge). Tests: `BtAudioTest` (7, includes the real capture), `UiRulesTest.bluetoothAudioFromTheStockModuleIsTheBluetoothSource`; `media_bluetooth.png` | DEVICE-VERIFY: no capture contains track (MI) frames. |
| B11 | DONE | Home expand button (80×80) → `waze.openFullScreen()`; Apps Waze tile allowed while moving; Home key returns. `UiInteractionTest.knobOpensTheFocusedTile` | |
| B12 | DONE | Apps CarPlay tile → `systemControls.isCarPlayAvailable()` / `openCarPlay()` (merge); an unrequested ZLink auto-launch within 60 s of connect is sent back behind Home (`system/SystemControlsImpl.kt`); allowed while moving (merge). Tests: `UiInteractionTest.carPlayOpensOnlyThroughSystemControls`, `carPlayOpensWhileMovingLikeWaze`, `hiddenCarPlayIsNotOffered`, `SystemAndroidTest.carPlayOpensOnTapAndAnUnrequestedAutoLaunchIsSentBack` | `install.sh` unhides ZLink by default. DEVICE-VERIFY whether ZLink auto-launches. |
| B13 | DONE | Settings "Sound" → `stockLauncher.openSettings()` (`main_setting`, stock Launcher fronted 0.9 s later) | The firmware has no direct command for its sound page; it is inside the stock settings menu. The tuned EQ is DEVICE-STAGE (K1). |
| B14 | DONE | Rail long-press on Home and Settings "Screen off" → `closeScreen()` (`main_close_screen`); wake on the first touch (`HomeActivity.dispatchTouchEvent`, merge), any car key, incoming call, safety alert and ACC on (`car/StockLauncherImpl.kt` StockHooks); Brightness opens the stock settings. Tests: `UiInteractionTest.railNavigatesAndLongPressOnHomeTurnsTheScreenOff`, `StockLauncherTest.screenOffIsTrackedAndWokenOnce` | DEVICE-VERIFY that a touch reaches HomeActivity with the backlight off. |
| B15 | DONE | Settings "Mercedes system settings" → `main_setting` | |
| B16 | DONE | 0x04/0x05 → `CarState.radar` (stock units); `CarOutline.kt` arcs (0–2 red, 3–4 amber, 5–6 green, ≥ 7 hidden) and an "Obstacle behind" line. Tests: `CanFrameDecoderTest`, `UiRulesTest.radarLevels`; `car.png` | DEVICE-VERIFY arc orientation and distance scale. |
| B17 | DONE | `ui/AppCatalog.kt`: launcher query off the main thread, pinned order then alphabetical, excludes our app, the stock launcher and WhatsApp; bounded 96 px icons; knob-scrollable grid. Test: `UiRulesTest.appCatalogPinsTheOwnersAppsAndHidesTheRest`; `apps.png` | Disabled packages have no launcher activity, so they never show. |
| B18 | DONE | `AppCatalog.kt` excludes `com.whatsapp`; SPEECH maps to nothing (`car/InputRouterImpl.kt`, `KeyPolicyTest.normalKeysGoThroughTheMapper`) | |

## C. Waze

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| C1 | DONE | `system/waze/WazeHostImpl.kt` ActivityView by reflection only if the ROM has `activities_on_secondary_displays`; `WazePanelView.kt` re-sends the launch when the panel returns. Test: `SystemAndroidTest.wazeHostSkipsEmbeddingWithoutMultiDisplayAndNavigatesFullScreen` | `install.sh --multidisplay` can add the feature. DEVICE-VERIFY embedding and touch/pinch forwarding on the MT6771 ROM. |
| C2 | DONE | Freeform fallback (`reassertFreeform`, "Tap to show Waze"), then tile; each unavailable strategy is logged; selectable in Settings | DEVICE-VERIFY freeform z-order (`install.sh --freeform`). |
| C3 | DONE | `system/WazeNotificationListener.kt` per-notification-key tracking, clears when navigation ends, RemoteViews text fallback; `ui/components/NextTurnChip.kt` on every page but Home. Tests: `SystemLogicTest.nextTurnTracksEachWazeNotificationAndClearsWhenNavigationEnds`, `nextTurnParserHandlesCommonWazeShapes`, `UiInteractionTest.nextTurnChipShowsOnEveryPageButHome` | DEVICE-VERIFY Waze's real notification text. |
| C4 | DONE | `docs/SEND-TO-CAR.md` section 8: leave the stock navigation-mixing setting on; no code changes it | Docs only, as required. |
| C5 | DEVICE-STAGE | `docs/SEND-TO-CAR.md` section 8 (same Waze account on both devices) | Owner setup (K6). |
| C6 | DONE | `system/sendtocar/RelayEngine.kt` (`/json?since=30m` stream, backoff, gate closes on screen off / standby / offline), `NtfyProtocol.kt` (2 KB, 30 min, dedupe persisted, topic check), `RouteParser.kt` (Waze links, `ll=`, plain query; never opens a URL), `NtfySendToCarRelay.kt` (`waze://` intent into the panel; toast only when Home isn't in front, merge); `SystemModule` wires it; Settings "Send to CLA" card with the zxing QR only after "Show setup code", parked, 60 s; "Route from iPhone" banner 4 s. Tests: `RelayEngineTest` (MockWebServer), `NtfyPolicyTest`, `RouteParserTest`, `UiRulesTest.setupQrCodeDecodesBackToTheUrl`, `sendToCarTextsNeverShowTheTopic`, `UiInteractionTest.setupCodeIsOnlyEverAQrCodeAndOnlyWhenParked`, `routeFromIphoneShowsBrieflyAndNeverOverAnAlert`, `SystemAndroidTest.relayIsDisabledWithoutATopicAndNeverInventsAPublishUrl`; `settings_setup_code.png` (fake URL), `settings_relay_disabled.png`, `overlay_route.png` | The topic is never logged or shown as text. DEVICE-VERIFY a live ntfy.sh stream over the SIM and the iPhone Shortcut end to end (K7). |

## D. Media

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| D1 | DONE | `media/MediaSessionRepository.kt` `getActiveSessions(null)` with a notification-listener fallback on SecurityException; `media/MediaSelection.kt` sticky picker (buffering counts as playing); transport goes to the shown source. Tests: `MediaSelectionTest` | |
| D2 | DONE | `media/ArtColors.kt` palette clamp (hue kept, near-black falls back to neutral); colours kept while the next art loads; 1.5 s crossfade in the UI. Tests: `ArtColorsAndBandsTest` | |
| D3 | DONE | `media/VisualizerSourceImpl.kt` Visualizer on session 0, `VisualizerArbiter` REAL/SYNTHETIC with hysteresis (3 s silence → synthetic, 400 ms of sound → real), synthetic phase speeds up with speed; energy from `MediaMotion.visualizerEnergy` on both sides (merge). Tests: `ArtColorsAndBandsTest` (arbiter, synthetic, energy) | DEVICE-VERIFY real vs silent capture through the amp relay. |
| D4 | DONE | `media/spotify/HandoffEngine.kt` decision table (only a Smartphone that isn't this unit, re-check before PUT), `HandoffScheduler`, `HandoffTriggers` (car wake, screen on; boot/network/USB/BT from CarCoreService), PKCE + `clahome://callback` in a locked WebView, encrypted token store with refresh; Spotify Connect device picker (merge). Tests: `SpotifyHandoffTest` (21), `HandoffSchedulerTest`, `SpotifyApiHttpTest`, `TokenStoreTest`, `SignInPolicyTest`, `UiInteractionTest.spotifyConnectPickerPinsTheCarWhenParked` | Tokens use an Android Keystore AES-256-GCM wrapper, not the deprecated androidx `EncryptedSharedPreferences` class the item names (SPEC section 5 allows it). Owner question. Sign-in on the unit is DEVICE-STAGE (K5). DEVICE-VERIFY that the unit appears in Spotify Connect. |
| D5 | DONE | YT Music on the unit through its session (D1); phone audio through the stock BT module (B10) | |
| D6 | DONE | `ui/pages/MediaPage.kt` sources, now playing with the visualiser, up next (≤ 4, "Nothing queued"); only supported controls; Bluetooth row active for BT audio (merge). `media.png`, `media_bluetooth.png`, `media_empty.png`, `media_moving.png`, `media_night.png` | |
| D7 | DONE | Client id only from `BuildConfig.SPOTIFY_CLIENT_ID`; no log prints it or a token; WebView console suppressed; `SpotifyTokens.toString` redacted | A repo and history scan for the client id found nothing. |

## E. Car data

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| E1 | DONE | `car/logcat/LogcatReader.kt` one tag-filtered `logcat -b main` child (seed `-t 600`, follow `-T 1`, restart with backoff); process destroyed as soon as the reader is cancelled (merge fix); no stock patch. Tests: `CarLogPipelineTest` | |
| E2 | DONE | `car/decode/CanFrameDecoder.kt`: 0x01, 0x02 keys, 0x03, 0x04/0x05, 0x06, 0x08 clock, 0x12, 0x35, 0x36, 0x7F; 0x37 and 0x0A logged once as unknown. Tests: `CanFrameDecoderTest` (13), `KeyCrossCheckTest` | 0x36 is decoded as the stock launcher does (`analyzeCarRunningInfoPro2`, speed/RPM), not just logged; 0x37 is logged as unknown. DEVICE-VERIFY 0x36 speed while driving. |
| E3 | DONE | `CarLogPipelineTest.rawSessionMatchesTheGroundTruth` (29.0–29.5 °C, 0 km/h, handbrake, low beam, 70,129 km), `wheelDoorsSessionTracksTheDoors` (SPEC §3 timeline), `rawSessionAcrossTheAccDipAndTheWakeBurst` | Two ground-truth values aren't in this CAN box's data: it never reports P (`iInP` false in every frame), and it has no fuel-level field (checked against the decompiled stock `CarRunInfo`). The test asserts UNKNOWN and null and says why (`docs/car-data.md`). |
| E4 | DONE | `car/decode/CallTracker.kt` (ID/IR/IC/IG/IF/IA/IB/MG/PB/PD, MX0); mapping in `docs/car-data.md` section 6. Tests: `CallTrackerTest` (9) | DEVICE-VERIFY with a real call: the captures contain none. |
| E5 | DONE | `car/FallbackCarDataSource.kt` (first healthy source wins); `CarModule.kt` plug-in point. Tests: `StockEventsAndSourcesTest` | The bridge itself isn't built, as required. |
| E6 | DONE | `car/CarLogPipeline.kt` STALE after 15 s, frames/s, last frame, restarts; UI: grey "No signal" pill and dimmed values on Home, Car page status lines, frames/s in diagnostics (merge). Tests: `CarLogPipelineTest.healthReportsFramesPerSecondAndGoesStale`, `UiRulesTest.staleCarDataIsShownAsStale`, `diagnosticsShowTheCarDataFrameRate`, `UiInteractionTest.staleCarDataSaysNoSignal`; `home_stale.png`, `car_stale.png` | |

## F. Steering wheel and knob

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| F1 | DONE | `car/InputRouterImpl.kt` next/previous only with no call; during a call the stock path, plus answer/hang-up through the stock BT service in reverse or on the original screen. Tests: `KeyPolicyTest`, `InputMapperTest` | |
| F2 | DONE | Volume/mute stay stock; the pill shows from VOL/MUTE keys (B8) | |
| F3 | DONE | Nothing consumes or blocks stock key handling; the log is read only | |
| F4 | DONE | Home: turn = skip (≤ 1 per 500 ms), push = play/pause, slide = rail; other pages: `ui/KnobFocus.kt` turn = selection, slide up/down = row, push = open, first push shows the focus, overlay buttons take the knob. Tests: `InputMapperTest.fastSpinFromTheCarSkipsOnlyTwice`, `UiInteractionTest.knobMovesBySelectionAndByRowOnTheAppsGrid`, `knobDrivesTheCallCardOnOtherPages`, `UiRulesTest.knobSlideMovesByRowsInAGrid`; `car_focus.png`, `phone_incoming_focus.png`, `overlay_call_active.png` | |
| F5 | DONE | Turn and slide are distinct log events (`KeyCrossCheckTest`); the injected DPAD/BACK keys are swallowed by `system/HomeActivityDelegateImpl.kt` while the log is healthy | |
| F6 | DONE | SPEECH maps to nothing (`KeyPolicyTest.normalKeysGoThroughTheMapper`) | |

## G. Overlays and priority

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| G1 | DONE | `core/Overlay.kt` priorities; producers in `car/CarOverlayProducer.kt` (safety while moving, low tyre, lights on when the driver's door opens while parked, climate 4 s, volume 1.5 s); call from `AppGraph`; `OverlayLayer.kt` geometry (Answer on the right, 110 px); the car card stays amber after a dismiss. Tests: `OverlayQueueTest` (14), `DrivingAndCarRulesTest`, `UiRulesTest.overlayButtonsPutAnswerOnTheDriversSide`, `UiInteractionTest.backDismissesAWarningAndTheCarCardStaysAmber` | The 2-minute "engine off" lights rule applies only once the CAN box has reported a real RPM; every capture reads 0x3FFF. DEVICE-VERIFY RPM with the engine running. |
| G2 | DONE | One visible overlay, queue and preemption in `core/Overlay.kt` (`OverlayQueueTest`); the UI renders only `overlays.visible`; the route banner only when nothing is up | |
| G3 | DONE | Call dim stops at x 1168 on Home, banners end at 1144 (`UiRulesTest.theCallDimNeverCoversTheMap`); volume pill per B8 | |
| G4 | DONE | `HomeActivityDelegateImpl.onNewIntent` ignores the stock launcher's injected HOME (`StockHooks.isInjectedHomeExpected`, merge); `car/PageKeeper.kt` as a second guard; knob navigation ignored under hardware layers. Tests: `SystemAndroidTest.theHomeKeyTheStockLauncherInjectsKeepsThePage`, `PageKeeperTest`, `KeyPolicyTest` | DEVICE-VERIFY after real reverse cycles. |

## H. System and deploy

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| H1 | DONE | `deploy/install.sh` sets HOME and verifies it; `system/CarCoreService.kt` stock-launcher watchdog (6 s grace, every minute, on every wake) via `stockLauncher.ensureRunning()` | DEVICE-VERIFY the brief stock-launcher flash at boot. |
| H2 | DONE | `CarCoreService.kt` follows screen on/off and MCU wake/standby, watchdog restarted on wake, work on `Dispatchers.Default` | |
| H3 | DONE | `car/DrivingStateProviderImpl.kt` `MovingHysteresis` (on > 5 km/h, off after 3 s below 3 km/h, timer-driven); night = low beam. Tests: `MovingHysteresisTest`, `DrivingAndCarRulesTest` | |
| H4 | DONE | `system/ConnectivityProviderImpl.kt` (SIM/Wi-Fi/hotspot by 172.20.10.0/28 or SSID, bars). Test: `SystemRulesTest` | Preferring Wi-Fi/hotspot over SIM is Android's default network choice; saving the hotspot is owner setup. |
| H5 | DONE | `system/WeatherProviderImpl.kt` Open-Meteo, 30 min, HTTPS, cached, clock-skew safe, stale after 12 h. Test: `SystemLogicTest.weatherRefreshAndCacheRules` | |
| H6 | DONE | `deploy/install.sh`, `deploy/rollback.sh`, `deploy/common.sh` (ANDROID_SERIAL required, `--dry-run`, timestamped backups, unhide ZLink, stock launcher verified enabled; rollback restores HOME, removes files, `screen_off_timeout=60000`, `stay_on_while_plugged_in=0`, reboots) | Written, never run. `bash -n` passes for every script; shellcheck isn't installed on this machine. |
| H7 | DEVICE-STAGE | `deploy/bootanim-off.sh` and `deploy/bootanim-restore.sh` (back up, then `debug.sf.nobootanimation=1` with a marker, typed confirmation) | Prepared, not run; last step with the owner (K3). |
| H8 | DONE | `app/build.gradle.kts` `SignWithPlatformKeyTask`; `assembleRelease` at the merge: signer SHA-1 27196e386b875e76adf700e7ea84e4c6eee33dfa. Test: `ManifestPolicyTest` (no sharedUserId, privapp XML == privileged permissions) | |
| H9 | DONE | `core/DataUsage.kt`, `system/DataUsageProviderImpl.kt` (NetworkStatsManager, billing period, every 5 min while collected); Settings "SIM data this month" with amber/red levels, a bar and an allowance button (merge). Tests: `SystemLogicTest.dataUsageWarningLevels`, `billingPeriodStartsAtLocalMidnightOnTheCycleDay`, `UiRulesTest.simAllowanceStepsAndUsageLevels`, `UiInteractionTest.simAllowanceStepsThroughTheLimits`, `simDataUnavailableHasNoAllowanceButton`; `settings.png`, `settings_data_exceeded.png` | DEVICE-VERIFY the `READ_NETWORK_USAGE_HISTORY` grant (install.sh falls back to the app-op). |

## I. Security

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| I1 | DONE | Secrets only in BuildConfig at build time; the publish URL drawn only as a QR; screenshots use `FakeServices.FAKE_PUBLISH_URL`; `RelayEngineTest` asserts logs hold no topic | At the merge, a scan of every tracked and new file and of the full git history found neither the ntfy topic nor the client id (checked without printing them). |
| I2 | DONE | `ManifestPolicyTest.exportedSurfaceIsMinimal` (HomeActivity, StockEventsReceiver; the listener is permission-protected); receivers check the action; StockEventSource bounds and tokenises extras; relay payload validated; Waze intents package-targeted; `media/spotify/SignInPolicy.kt` locked WebView. Tests: `SignInPolicyTest`, `StockEventsAndSourcesTest`, `RouteParserTest` | |
| I3 | DONE | `res/xml/system_network_security_config.xml` (no cleartext, system CAs), `usesCleartextTraffic=false`; `ManifestPolicyTest.noSharedUserIdAndCleartextIsOff` | |
| I4 | DONE | `app/proguard-rules.pro` strips `Log.d/v` in release; logs carry fixed strings, enum names and exception class names only; call lines, BT names and route labels are never logged | |
| I5 | DEVICE-STAGE | `docs/STATUS.md` "Device-level risks"; `docs/SEND-TO-CAR.md` section 7 | Hardening decisions are the owner's (K8). |

## J. Performance

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| J1 | DONE | Lazy graph, cheap constructors, module start off the main thread; the Apps package query in `produceState` on IO; see `docs/PERFORMANCE.md` | DEVICE-VERIFY cold start < 1.5 s (`am start -W`). |
| J2 | DONE | Layer-isolated blobs, visualiser and progress (`graphicsLayer`, draw-phase reads); call timers recompose once a second. Tests: `RecompositionTest` (3) | DEVICE-VERIFY 60 fps on the MT6771 (`dumpsys gfxinfo`). |
| J3 | DONE | One tag-filtered car logcat child, regex-free parsing, bounded SharedFlows; the BT audio follower is a second tag-filtered child that stops in standby | Sharing one logcat process was declined at the merge (see `docs/requests/media.md`). |
| J4 | DONE | Art ≤ 512 px, queue art 96 px in a 16-entry LRU, launcher icons 96 px; release APK 2,450,004 bytes; R8 on, reflection targets framework classes only (`app/proguard-rules.pro`) | |

## K. Device stage (with the owner)

| ID | Status | Evidence | Notes |
| --- | --- | --- | --- |
| K1 | DEVICE-STAGE | Settings → Sound opens the stock settings (B13) | Sound tuning with the owner. |
| K2 | DEVICE-STAGE | ZLink unhidden by `install.sh`; CarPlay tile (B12) | Wireless CarPlay pairing. |
| K3 | DEVICE-STAGE | `deploy/bootanim-off.sh` / `bootanim-restore.sh` (H7) | Last step. |
| K4 | DEVICE-STAGE | `deploy/rollback.sh` restores the keep-awake settings (H6) | |
| K5 | DEVICE-STAGE | Spotify sign-in page (parked only) and the Connect picker | Sign in on the unit; pin the car in the picker if automatic matching fails. |
| K6 | DEVICE-STAGE | `docs/SEND-TO-CAR.md` section 8 (C5) | |
| K7 | DEVICE-STAGE | `docs/SEND-TO-CAR.md` Shortcut setup; Settings setup QR (C6) | |
| K8 | DEVICE-STAGE | `docs/STATUS.md` "Device-level risks" (I5) | |
