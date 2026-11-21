# CLA Home: expert review and outcomes (2026-11-21)

Four independent reviewers looked at `main` at `cd77d32` (the audited merge). Every finding was verified against the
code, the car log captures and the decompiled stock launcher before acting on it. Real P0/P1s were fixed, and so was
every P2 that was cheap and safe; the rest are deferred with a reason, or explained as not a defect.

**All fixes are in one commit: `fix: expert review findings`, the first commit after `cd77d32`.** "Fixed" below
means fixed in that commit. DEVICE-VERIFY means the code is complete with a runtime fallback, but the behaviour needs
the unit (no device access in this workflow).

Gates after the fixes: `clean assembleDebug testDebugUnitTest lintDebug` green (364 JVM tests, 0 failures; lint: no
issues), `recordRoborazziDebug` (41 goldens, the targeted ones viewed), `assembleRelease` platform-signed with signer
SHA-1 `27196e386b875e76adf700e7ea84e4c6eee33dfa`, 2,499,156 bytes. Secret scan of the tree, the diff and the full
history: neither the ntfy topic nor the Spotify client id appears (checked without printing them).

Totals: 66 findings (1 P0, 23 P1, 42 P2; some overlap between reviewers). 56 fixed (several marked DEVICE-VERIFY), 5
fixed in part with the rest deferred for a stated reason (#3, #10, #17, #19, #48), 2 deferred to the device (#61,
#65), 3 not code defects (owner decisions or sign-off: #46, #47, #58). Every P0 and P1 is fixed or addressed.

Owner decisions were kept as they are, and none of the findings asked to change them: left rail with icons only;
motion always drifting and livelier with speed (the new screen-off pause only applies while the backlight is off);
no WhatsApp and the voice key unused; Answer/Hang-up as next/previous only without a call; TPMS hidden as unsupported;
the ntfy.sh relay; the stock OS untouched (no stock file, setting or preference is written; the floating ball is
handled by an owner step, not by editing the stock launcher's prefs).

## The reviewers' verdicts

### 1. Senior automotive Android / car-OS platform reviewer

> NOT READY for the car yet. Lint 0 issues, 325/325 tests. The CAN decoder matches CanboxParse.java and the key policy
> matches the stock handleKey. Gaps a real ignition cycle will hit: (1) the safety lockouts fail open when the CAN log
> goes stale; (2) the standby state is lost after the stock launcher force-stops our app at ACC off, firing a Spotify
> handoff that pulls the iPhone's playback; (3) the stock MainService draws a system-uid floating ball over our left
> rail; (4) two Waze embedding failure modes go undetected; (5) the deploy and crash-loop safety nets have holes that
> can leave the unit without a HOME, with adb reachable only over Wi-Fi. None needs an owner decision to change.

### 2. Automotive HMI / UI-UX reviewer

> Close to the approved design and mostly safe, but not ready to ship. No P0; 7 P1s and 15 P2s: the glow cap still
> 35 %; the song glow invisible because of the colour clamp; the knob can't reach the call card on Home and toggles
> music while a call rings; a right arrow for UK motorway exits; Settings rows open the full-screen stock settings
> while moving; the active-call card blocks the whole UI; safety alerts not shown over Waze or CarPlay full screen.

### 3. Senior mobile security engineer

> No P0. Secrets are clean across 18 revisions. The relay validation, PKCE, WebView lockdown, network config, token
> encryption and logging hygiene are solid. 3 P1s: any app can forge the stock launcher's logcat lines (car state,
> keys, calls, the MainService watchdog); the MCU wake/standby and ZLink broadcasts are accepted from any sender (I2
> "validate the sender" unmet); install.sh's privapp guard checks the harmless direction, not the boot-loop one. The
> rest are P2 hardening items and device-level recommendations.

### 4. Requirements auditor

> NOT READY to call complete. All 87 IDs traced; tests and lint green; no item missing outright, so no P0. Six items
> are PARTIAL that COVERAGE.md marked DONE: A3 (glow cap 35 %, not 39 %), G1 (alerts invisible over Waze/CarPlay
> full screen), A12 (lockout checked only at launch), H3 (speed source fails unsafe), B6/A6/E3 (this CAN box never
> reports fuel or gear P; the goldens hide it behind a fake 6.4), H4 (nothing saves the iPhone hotspot). COVERAGE also
> overclaims J4 (no APK size check) and D4 (token storage deviates from the named class).

## Findings and outcomes

Severity is the reviewer's. Requirement IDs are in brackets.

### Platform reviewer

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 1 | P0 | Stale CAN speed keeps "parked" forever: lockouts and safety alerts fail open, GPS never takes over [A12, H3, G1] | **Fixed.** `car/DrivingStateProviderImpl.kt` `SpeedFusion`: CAN speed counts only while fresh (not stale, frame within 15 s); GPS runs whenever the unit is awake and takes over; with no fresh source the result is not fresh and `withHysteresis` keeps the last `moving` (fail closed); a 2 s tick re-checks freshness. Test: `SpeedFusionAndRestoreTest.aStaleCanZeroNeverKeepsTheCarParkedWhileGpsSaysItMoves` (CAN 0, stale, GPS 40 → moving), `withNoFreshSourceTheLockoutHoldsItsLastState`. |
| 2 | P1 | Standby flag lost when the stock launcher force-stops us at ACC off: handoff, relay, animations and watchdog run in standby [H2, D4, C6, H5] | **Fixed.** Verified in `MainService.enterAcc` (broadcast, then `stopOtherAPP` force-stops every package with a task). The pipeline rebuilds standby from the seed (last `onEnterStandbyMode`/`onWakeUp` or the base info's `iAccOpen`) and publishes it without events (`RestoredAcc`); `StockEventSourceImpl` also loads the value saved earlier this boot (`DeviceAccStore`, device-protected, kernel boot id); `StockStatus.restored` tells consumers; `SpotifyHandoffImpl` waits for it (5 s) and skips automatic triggers in standby. Tests: `LogOriginAndSeedTest.theSeedRebuildsStandbyAfterTheStockLauncherForceStoppedUs`, `SpeedFusionAndRestoreTest.standbyIsRestoredFromTheSeedWithoutEmittingEvents` and two more. |
| 3 | P1 | The stock MainService draws a floating-ball system window over our rail [A5, H1] | **Addressed, DEVICE-VERIFY.** Confirmed in the decompiled `NavigationBarUtil`/`FloatingBallLayout` (system-uid `TYPE_SYSTEM_ALERT`, left edge, vertically centred; `closeNaviThread` doesn't even hide it). No app can hide a system-uid window, and writing the stock launcher's prefs would change the stock OS (owner decision), so: an owner step to drag it once below the Apps icon (it saves `mLayoutx/mLayouty`), where the rail has no target. Documented in `docs/STATUS.md` (Known limitations, Owner setup, Still needs the car) and `docs/car-data.md` section 7. Its size is unknown without the unit. |
| 4 | P1 | ActivityView "STARTED" doesn't prove Waze landed in the panel; a silent fallback to the main display pops Waze over Home [C1, C2] | **Fixed, DEVICE-VERIFY.** `system/waze/WazePanelView.kt` verifies every start 1.5 s later with `IActivityManager.getAllStackInfos` (`Hidden.displaysWithPackage`, MANAGE_ACTIVITY_STACKS): Waze only on the main display fails the strategy ("Waze opened on the main display") and brings our Home back; without the stack list it falls back to "Waze covered our Home". The panel re-sends the launch only when Waze isn't on our display. |
| 5 | P1 | Expand releases the ActivityView before relaunching Waze (DESTROY_CONTENT_ON_REMOVAL race) [B11, C1] | **Fixed, DEVICE-VERIFY.** `WazeHostImpl.openFullScreen` no longer releases the panel: it launches with `launchDisplayId = DEFAULT_DISPLAY` + fullscreen, which Android 9 handles by reparenting the existing task ("reparentToDisplay"). When the panel shows again it takes Waze back at once (no 30 s wait) when the stacks say it is elsewhere. |
| 6 | P1 | The stock-launcher watchdog can pull the driver out of Waze/CarPlay while driving, every 10 min while the log is silent [H1, A12, B12] | **Fixed.** `StockLauncherImpl.ensureRunningNow` runs only while our Home is in front and the car is parked (`mayInterrupt`), and `CarCoreService` only runs the cycle in that state; replayed lines never count as a fresh log (see 9); after 2 launches with no frames it gives up for the process and says why (`StockHooks.stockServiceProblem`, a "Stock service" line in diagnostics). Since it only ever interrupts our own Home, returning to Home is returning to the previous app. Tests: `StockLauncherTest.theWatchdogNeverCoversCarPlayOrWazeOrInterruptsWhileDriving`, `theWatchdogGivesUpAfterTwoLaunchesWithoutCarDataAndSaysSo`. |
| 7 | P1 | install.sh checks the privapp whitelist only for stale entries; the boot-loop direction is unchecked; adb only over Wi-Fi [H6, H8] | **Fixed** (with #42). aapt2 mandatory; prints `ro.control_privapp_permissions`; reads every requested permission's protection level from the device (`pm list permissions -f`) and refuses if a privileged one isn't whitelisted, whatever the property says; stale entries only warn; over Wi-Fi adb it asks to confirm a non-Wi-Fi recovery path. `ManifestPolicyTest.mergedManifestPermissionsAreAllClassifiedAndPrivilegedOnesWhitelisted` checks the merged debug and release manifests (every permission classified, privileged ones whitelisted). DEVICE-VERIFY the `pm` output format. |
| 8 | P1 | No crash-loop guard for a system priv-app HOME [H1, H6] | **Fixed.** `CrashGuard.kt`: an uncaught-exception handler (installed first in `ClaHomeApp.onCreate`) records timestamps in device-protected storage; 3 crashes within 120 s in one boot trip safe mode for that APK: HomeActivity clears our own HOME preference (no permission needed for our package) and starts the stock Launcher (which starts MainService), CarCoreService and the receivers stand down. A different APK (size/time stamp) starts clean; `install.sh` also deletes the record. Tests: `GuardRulesTest` (trip rule, per build, across boots). |
| 9 | P2 | Replayed seed lines mark the source healthy "now" [H1, E6] | **Fixed.** Seed lines update state but never touch health, and show as stale until the first live line. Test: `LogOriginAndSeedTest.seedLinesNeverMarkTheSourceHealthyAndShowAsStaleUntilALiveLine`. |
| 10 | P2 | On Android 9 logcat filters tags client-side: both children read the whole main buffer; the seed is mostly noise [J3] | **Fixed in part.** Verified with the capture (20 % of lines in our tags). `docs/PERFORMANCE.md` corrected; the seed raised to `-t 5000`. **Deferred:** `--pid` (the BT analyzer tag may come from another process, so a pid filter could silently drop the BT lines: DEVICE-VERIFY first) and merging the BT reader into the pipeline (needs a new core contract and a replayed SharedFlow; measure with `top` on the unit first). |
| 11 | P2 | Screen off via `main_close_screen` doesn't pause the blob loop or the visualiser [J2] | **Fixed.** Both gates include `StockHooks.screenOff` (UiModule `BlobBackground active`, `VisualizerSourceImpl.watch`). A4 still holds: this applies only while the backlight is off. |
| 12 | P2 | After a logcat restart, `-T 1` drops the gap and replays the newest line as a live key [F1, F5] | **Fixed.** `ResumeFilter` restarts from the last delivered line's timestamp (`-T '<time>'`) and skips what was already delivered; `LineAgeClassifier` makes lines more than 2 s old state-only (with a safety valve if the clocks disagree); replayed ACC lines update the standby flag without events. Tests: `aRestartedFollowerResumesAfterTheLastLineItDelivered`, `linesReplayedSecondsLateAreStateOnly`. |
| 13 | P2 | The call-aware wheel mapping depends on BT parsing, and an Active call never expires [F1, E4] | **Fixed.** `CallTracker.expire` ends an active call after 15 min with no BT log line at all; a wheel key during a call with a BT log silent for over 60 s is logged once. 15 min rather than 10 so a quiet long call isn't cut (DEVICE-VERIFY with real calls). Test: `anActiveCallWithNoBluetoothTrafficForAQuarterHourEnds`. |
| 14 | P2 | The HOME guard swallows a deliberate Home press [G4] | **Fixed.** The injected KEYCODE_HOME only ever arrives as a HOME intent, which the delegate already ignores during the window, so `PageKeeper` could only undo deliberate navigations (rail, knob star, knob Back). Removed, with its test. |
| 15 | P2 | bootId from the wall clock forgets the primed pid after a clock change [H1] | **Fixed.** `car/BootId.kt` reads `/proc/sys/kernel/random/boot_id` (wall-clock fallback only if unreadable); used for the primed pid and the saved ACC state. |
| 16 | P2 | bootanim-off.sh edits /system/build.prop in place [H7] | **Fixed.** It now pushes `deploy/clahome-bootanim.rc` to `/system/etc/init/` (`on early-init` / `setprop debug.sf.nobootanimation 1`) via a temp name, SHA-1 check and atomic rename, refusing with < 1 MB free; restore deletes the file (and removes a legacy build.prop line if present). Never run (K3). |
| 17 | P2 | Speed only from 0x36 about every 2.5 s; 0x35 has no speed [E2, H3, B6] | **Fixed in part.** `docs/car-data.md` now says 0x35 carries no speed; GPS fusion covers stale or stuck CAN speed. **Deferred:** blending GPS whenever the CAN sample is over 1.5 s old: the reviewer made it conditional on the driving rate, which every capture (parked) can't show. DEVICE-VERIFY. |

### HMI / UX reviewer

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 18 | P1 | The glow cap is still 35 %, not the owner's 39 % [A3] | **Fixed.** `MediaMotion.MAX_GLOW = 0.39f` (0.273 parked, 0.39 from ~126 km/h); comments, tests and goldens updated; the stale STATUS owner question removed. |
| 19 | P1 | The song glow is effectively invisible: the text clamp darkens the glow colours too [A3/A4/D2] | **Fixed, DEVICE-VERIFY the look.** `MediaColors` gained `glow1/glow2`; `ArtColors` clamps the card tint against the music card's new opaque #0E0E12 base (c1 at 33 %, luminance ≤ 0.06) and the glow separately (hue kept, HSV value 0.6-0.85, minimum saturation, greys stay grey); `BlobBackground` uses the glow colours. Test: `theGlowIsVisibleInTheSongsColourButNeverAWhiteHaze` (≥ 12 % rise at the parked glow). **Deferred:** dithering the 64 px mask (scaling noise up 10× would itself band; check banding on the panel first). |
| 20 | P1 | On Home the knob can't reach the call card, and pushing toggles music while a call rings [F4/G1] | **Fixed.** `InputContext.callCardShown` (ringing or dialing card, not on the Phone page): on Home the knob then maps to FocusPrev/FocusNext/Activate. Warnings keep F4's Home mapping on purpose: they cover only the top of the music card (the transport stays visible and usable) and knob Back already dismisses them. Test: `onHomeTheKnobAnswersTheCallCardInsteadOfTogglingTheHiddenMusic`. |
| 21 | P1 | The next-turn chip shows a right arrow for UK motorway exits [C3] | **Fixed.** The parser settles the side first ("exit" + "left" = slight left, + "right" = slight right, bare "exit" = EXIT); the chip draws slight arrows and a left slip road for a bare exit, never TurnRight. Test: `motorwayExitsTakeTheirSideAndABareExitIsNeverARightTurn`. DEVICE-VERIFY Waze's real text. |
| 22 | P1 | Settings rows open the full-screen stock settings while moving [A12] | **Fixed.** `SettingsRow.lockedWhileMoving` for Sound, Brightness and Mercedes system settings: grey label, "When parked", lock icon, tap and knob disabled; Screen off and Spotify account stay. Golden `settings_moving.png`; test `DrivingLockoutRulesTest.stockFullScreensLockWhileMoving`. |
| 23 | P1 | The active-call card blocks the whole UI, including the rail, for the call [G1/G3] | **Fixed.** Ringing and dialing keep the full card and dim; an answered call is a compact, non-modal banner in the banner slot (name, timer, 88 px Hang up) with no dim and no touch swallowing; the knob stays on the page and the wheel hangs up. Golden `overlay_call_active.png`. |
| 24 | P1 | Safety alerts and the call card aren't shown while Waze or CarPlay is full screen [G1] | **Fixed, DEVICE-VERIFY z-order.** `ui/overlay/OutsideOverlayWindow.kt`, owned by `CarCoreService`: a not-focusable, not-touchable `TYPE_APPLICATION_OVERLAY` window (SYSTEM_ALERT_WINDOW, granted by the platform certificate) sized to the element, drawing the same safety banner and volume pill composables while HomeActivity isn't visible. Calls outside Home are left to the stock `FloatSystemCallDialog`, which the stock BT service shows over other apps; a second call UI would duplicate it. Test: `DrivingLockoutRulesTest.safetyAlertsAndTheVolumePillShowOverOtherAppsButNeverOverHome`. |
| 25 | P2 | Knob focus on a ringing call defaults to Decline; the first push does nothing [G1/F4] | **Fixed.** `initialOverlayFocus`: Answer for ringing, Hang up for dialing; with a focus set, the first push acts. |
| 26 | P2 | The volume pill collides with the Waze expand button [B8] | **Fixed.** The pill starts at y 152, below the button. Golden `overlay_volume.png`. |
| 27 | P2 | The Waze panel has square corners [A1] | **Fixed, DEVICE-VERIFY with the real ActivityView.** Corner radius on the panel's background, plus background-coloured corner masks drawn by Compose above the SurfaceView. |
| 28 | P2 | The Media seek bar's hit area is 16 px, and the thumb shows while seeking is locked [A8] | **Fixed.** An 80 px strip takes taps and drags (one seek when the finger lifts); the thumb only when seeking works. |
| 29 | P2 | The knob focus ring never clears [F4] | **Fixed.** Cleared on any touch-down (observed, not consumed) and 8 s after the last knob move; the ring is 4 px with a 9 % white wash. |
| 30 | P2 | Liked state turns the heart tile metal with an outline glyph [A2] | **Fixed.** Plain button tile; liked = filled heart in white, not liked = outline in silver. |
| 31 | P2 | The Waze tile loses its label while navigating [B17/C3] | **Fixed.** "Waze" stays, the turn goes underneath as one line. |
| 32 | P2 | The Send-to-CLA on-screen instructions aren't enough [C6] | **Fixed.** Three short steps under the QR plus "Full guide: docs/SEND-TO-CAR.md"; the disabled state points to the guide. The URL is never shown as text. |
| 33 | P2 | The Waze strategy and SIM-limit buttons work while moving [A12] | **Fixed.** Disabled while moving (grey, "when parked"), in the UI and in the actions. |
| 34 | P2 | `PhoneModel.moving` is unused: "Open phone" opens the stock dialpad/contacts while moving [A12/B9] | **Fixed, owner question.** Default chosen from A12's text: "Open phone" and the recent-call rows lock while moving except during a call. `docs/STATUS.md` owner question 3 asks whether the stock phone UI should count as a driving interface. Golden `phone_moving.png`. |
| 35 | P2 | Climate-off set points stay white; some colours ignore night [B7/A11] | **Fixed.** Set points grey while off; the safety subline colour derives from the ink (never above the #E0E0E0 night white); the Waze tile's text follows night (`WazeHost.setNightMode`). |
| 36 | P2 | The parking-sensor line is always amber [B16] | **Fixed.** `radarAttention`: red at level ≤ 2, amber otherwise, matching the arc. |
| 37 | P2 | Phone page call buttons have icons but no labels [G1/A8] | **Fixed.** A label under each icon in the 110 px buttons. |
| 38 | P2 | Locked empty-state app buttons on Home still look like buttons [A12/A8] | **Fixed.** While locked: no button surface, 45 % opacity. Not added: a "Resume Spotify" button; with a session to resume, the music card's own transport already shows. |
| 39 | P2 | The next-turn chip can't be tapped to get back to the map [C3] | **Fixed.** Tap goes to Home (where the map is); provided once through `LocalNextTurnClick`. Test: `nextTurnChipShowsOnEveryPageButHome`. |

### Security engineer

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 40 | P1 | Car data, keys, calls and ACC trust any process that logs with the stock tags [E1, I2, G1, A12] | **Fixed, DEVICE-VERIFY the uid.** Both logcat children add `-v uid`; `LogLine` parses `( 1000: 2099)`; `LogOriginFilter` accepts only the system uid once uids are seen (fixtures and a uid-less logcat degrade to accepting, flagged "uid unchecked" in diagnostics); rejected lines are counted; `stockPid` comes only from accepted lines; each line is processed inside a try so one malformed line can't end the collector. Tests: `LogOriginAndSeedTest` (4 tests). |
| 41 | P1 | MCU wakeUp/enterStandbyMode and ZLink broadcasts are accepted from any sender [I2, A4, B12] | **Fixed.** Verified that the stock MainService sends the MCU actions (system uid). The runtime registration and a dedicated manifest receiver require `INTERNAL_SYSTEM_WINDOW` from the sender; ZLink has its own unprotected receiver, and its one effect (sending an unrequested CarPlay behind Home) is limited to once per 5 min. DEVICE-VERIFY `callerUid=1000` in `dumpsys activity broadcasts`. Tests: `ManifestPolicyTest.exportedSurfaceIsMinimal`, `GuardRulesTest.aSpoofedZlinkStatusCanPullHomeOverCarPlayAtMostOncePerFiveMinutes`. |
| 42 | P1 | install.sh privapp check guards the harmless direction; silently skipped without aapt2 [H6, H8] | **Fixed** (see #7); PERMISSIONS.md's description of the guard corrected. |
| 43 | P2 | Send-to-CLA: no rate limit on started routes; replay protection can be evicted [C6] | **Fixed.** `StartLimiter` (1 per 30 s, 5 per 10 min, excess logged as `RATE_LIMITED`), applied after the burst settles so the newest route still wins; only accepted ids are remembered; a persisted watermark (newest accepted time) rejects older replays. Tests: `startedRoutesAreRateLimitedSoALeakedTopicCantKeepReroutingWaze`, `startLimiterAllowsOnePerGapAndFivePerWindow`, `anythingOlderThanTheNewestAcceptedRouteIsAReplayEvenIfItsIdWasForgotten`. |
| 44 | P2 | Spotify sign-in leaves the web session cookies when abandoned, denied or failed [D4, I2] | **Fixed.** Cleared on cancel/denied, on a state mismatch or invalid callback, in a `NonCancellable` finally around the exchange, and in `onDestroy` when finishing. |
| 45 | P2 | WebView: main-frame POSTs skip the host allowlist; old WebView provider not gated [I2] | **Fixed, DEVICE-VERIFY the frame hosts (K5).** `shouldInterceptRequest` blocks main-frame requests to non-account hosts; frames only from Spotify and its captcha vendors (suffix list); a WebView older than Chromium 80 is refused with "Update Android System WebView first". Tests in `SignInPolicyTest`. |
| 46 | P2 | The ntfy topic in BuildConfig can be read by every app; R8 output contains it [C6, I1] | **Superseded (2026-11-21).** The owner then decided the topic must not be in the APK (REQUIREMENTS C6 "Secret"): `BuildConfig.NTFY_TOPIC` is gone, the build never reads the topic file, `deploy/provision-ntfy.sh` (run by `install.sh`) writes it into the app's device-protected storage through adb's stdin, and `NtfyTopicStore` reads it at runtime. The APKs and the R8 mapping were checked not to contain it (`docs/SECURITY.md` "Resolved"). Original outcome: not a code defect at the time (C6 then put it in BuildConfig). |
| 47 | P2 | D4 names EncryptedSharedPreferences; a custom Keystore wrapper is used [D4] | **Not a defect in security; owner sign-off pending.** COVERAGE D4 now says "DONE pending the owner's answer"; STATUS owner question 1. |
| 48 | P2 | ACTIVITY_EMBEDDING is redundant on Android 9; PERMISSIONS.md justifications are wrong [H8] | **Fixed in part.** PERMISSIONS.md rows corrected (MANAGE_ACTIVITY_STACKS for ActivityView's TaskStackListener and our stack reads, INJECT_EVENTS for ActivityView's input forwarder, INTERNAL_SYSTEM_WINDOW for our display). **Deferred:** removing ACTIVITY_EMBEDDING, as the reviewer advised, only after the embedded panel is seen working without it on the unit. |
| 49 | P2 | install.sh doesn't verify the pushed APK/XML before rebooting [H6] | **Fixed.** SHA-1 of the pushed APK and XML checked on the device before chown/reboot; a mismatched APK is removed. |
| 50 | P2 | Device-level risks: recommendations for the owner [I5] | **Fixed (docs).** `docs/SECURITY.md`: what root adb on Wi-Fi and the public test key expose, and the recommendations (network adb off outside deploys, own APKs only, topic rotation, a non-Wi-Fi way in, WebView update). The device changes themselves are the owner's (K8). |

### Requirements auditor

| # | Sev | Finding | Outcome |
| --- | --- | --- | --- |
| 51 | P1 | Safety alerts and the call card invisible while Waze/CarPlay are full screen; COVERAGE G1 said DONE [G1] | **Fixed** (see #24). COVERAGE G1 rewritten with the overlay window and the stock call window. |
| 52 | P1 | Glow cap still 35 % [A3] | **Fixed** (see #18). |
| 53 | P1 | Parked-only lockout checked only at launch [A12] | **Fixed, DEVICE-VERIFY.** `system/ParkedOnlyGuard.kt`: while moving with our Home not in front, the focused task is checked every 2 s (`getFocusedStackInfo`, MANAGE_ACTIVITY_STACKS; REAL_GET_TASKS would add a privileged permission); anything but Waze, ZLink, the stock launcher, us or system UI gives way to our Home. Logged once if the ROM won't say. Test: `GuardRulesTest.fullScreenAppsLeftOpenWhenPullingAwayGiveWayToHome`. |
| 54 | P1 | Speed source fails unsafe: CAN 0 disables GPS for good, stale CAN freezes the speed [H3] | **Fixed** (see #1): GPS always on while awake, overrides a CAN 0 after 5 s above 10 km/h (logged once), stale CAN ignored; the speed source shows in diagnostics. Test: `gpsOverridesACanSpeedThatKeepsReadingStopped`. |
| 55 | P1 | Fuel is never available on this car; COVERAGE claims DONE; goldens fake 6.4 [B6] | **Fixed (UI and docs), owner question.** The Home card shows the average speed in the Fuel slot unless a CAN box ever reports consumption; the Car page drops the "Average fuel" cell; `Samples.carParked` has no fuel; new golden `home_engine_off.png` (no fuel, range "—"). COVERAGE A6, B6, E3 are PARTIAL with the hardware reason; owner question 2. |
| 56 | P1 | The iPhone hotspot is never saved as a fallback network, and no doc says how [H4] | **Fixed (docs).** Owner step in `docs/STATUS.md` "Owner setup on the unit": join the hotspot once in Android's Wi-Fi settings; Android then prefers it over SIM data. Not added: an install.sh flag reading hotspot credentials from a secret file; joining once on the unit needs no new secret on the Mac. |
| 57 | P2 | "APK size is checked" isn't [J4] | **Fixed.** `signReleaseWithPlatformKey` fails above 4 MiB and prints the size (2,499,156 bytes now). |
| 58 | P2 | Token storage isn't the named EncryptedSharedPreferences [D4] | **Not a defect in security; owner sign-off pending** (see #47). |
| 59 | P2 | The climate card may pop up on automatic fan changes in AUTO [B7] | **Fixed, DEVICE-VERIFY.** Feedback only when a driver-set field changes; the fan counts only in manual mode (`CarRules.climateControls`). Test: `theClimateCardOnlyCountsWhatTheDriverSets`. |
| 60 | P2 | A spoofable standby broadcast can freeze the motion and pause the relay [I2] | **Fixed** (see #41): the MCU broadcasts now need a platform signature permission, so only the stock launcher can send them; the log carries the same events. |
| 61 | P2 | The Brightness row opens the same stock dialog as Sound [B14] | **Deferred, DEVICE-VERIFY.** Whether the backlight is Android-driven decides it: if it is, a slider writing `Settings.System.SCREEN_BRIGHTNESS` replaces the stock path; until then the stock path stays (now parked only). Documented in COVERAGE B14 and STATUS. |
| 62 | P2 | A Waze crash leaves a black panel; the freeform path has no test [C1] | **Fixed.** While shown, the panel checks every 5 s and relaunches Waze into itself when its task is gone (or it is elsewhere), at most every 10 s. New test `SystemAndroidTest.freeformFallbackPinsWazeToThePanelBoundsInAFreeformWindow` (launch bounds, windowing mode 5, Home back when the panel hides). |
| 63 | P2 | Topic validation accepts 24-64 chars; a malformed file breaks the build [C6] | **Superseded (2026-11-21).** The "exactly 32 chars" fix no longer applies: the topic left the build (see #46), and the rule is now 24–64 chars of `[A-Za-z0-9_-]` (REQUIREMENTS C6; the owner's topic is 32), checked on the Mac by `deploy/common.sh` `ntfy_topic_check`, on the unit after provisioning, and by `NtfyProtocol.parseTopic` at runtime. A malformed file stops `install.sh` and `provision-ntfy.sh` before anything changes; on the unit, a missing or invalid file leaves the relay DISABLED. The build can't break over it any more. |
| 64 | P2 | While moving, the 24-tile cap can drop the Settings tile [A12] | **Fixed.** `cappedWhileMoving` caps only the middle list; the pinned tiles and Settings always stay. Test: `theMovingCapAlwaysKeepsThePinnedTilesAndSettings`. |
| 65 | P2 | The stock call float window may duplicate our call card [B9] | **Deferred, DEVICE-VERIFY.** No capture contains a call, so there is no evidence either way; recorded in COVERAGE B9 and STATUS ("Still needs the car"). Outside Home the stock window is relied on (see #24). |
| 66 | P2 | First composition does Waze-host disk and binder work on the main thread [J1] | **Fixed.** `createPanelView` returns at once and picks the strategy on the next main-loop turn; the boot-constant feature flags are read once, warmed off the main thread with the preferences. |
