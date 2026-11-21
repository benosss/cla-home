# CLA Home: status (expert review fixes on top of the audited merge, 2026-11-21)

`docs/COVERAGE.md` has the per-requirement table: every REQUIREMENTS ID with its status and evidence. This file covers how the build got here, what was verified, what still needs the car, and the open questions for the owner.

## How this build came together

1. **Integration (2026-11-20).** One agent wrote all four areas on `main` under an "essentials only" instruction (commit `93e6071`). The result had gaps and shortcuts.
2. **Audit (2026-11-20/21).** Four area agents each audited their area against `docs/REQUIREMENTS.md`, filled the gaps and fixed bugs on their own branch:
   - `audit/system` (139 tests)
   - `audit/car` (154 tests)
   - `audit/media` (161 tests)
   - `audit/ui` (153 tests)
3. **Merge (2026-11-21).** The branches were merged into `main` in the order system, car, media, ui (merge commits `0176986`, `f0abd36`, `395c492`, `0fb89ca`). The cross-area requests were then applied (below), and one new owner decision was put in: CarPlay can open while moving (A12/B12).
4. **Expert review (2026-11-21).** Four reviewers (car-OS platform, HMI/UX, mobile security, requirements audit) reviewed `cd77d32`: 1 P0, 23 P1, 42 P2 (66 findings). Every finding was verified against the code and the decompiled stock launcher; the real P0/P1s and the cheap, safe P2s were fixed in one commit ("fix: expert review findings"). `docs/REVIEW.md` has every verdict and every finding with its outcome.

Nothing was installed on, pushed to or run on the head unit. The deploy scripts were not run.

## Gates (run on the tree with the review fixes)

| Gate | Result |
| --- | --- |
| `scripts/gradle-locked.sh clean assembleDebug testDebugUnitTest lintDebug` | Green. 364 JVM tests, 0 failures, 0 skipped (40 of them are screenshot tests). Lint: no issues (0 errors, 0 warnings). |
| `scripts/gradle-locked.sh recordRoborazziDebug` | 41 goldens in `app/src/test/screenshots/` (core harness + 40 UI). The glow colours changed every background, so every UI golden changed; the ones the fixes target were viewed (Home, engine off, call card, active call, volume, safety, Media, Apps moving, Car focus, climate off, Settings, Settings moving, setup code, Phone moving). New: `home_engine_off`, `settings_moving`, `phone_moving`. |
| `scripts/gradle-locked.sh assembleRelease` | Green: R8 and lint-vital, then `signReleaseWithPlatformKey`. Signer SHA-1 `27196e386b875e76adf700e7ea84e4c6eee33dfa`, confirmed again with `apksigner verify --print-certs`. `app/build/outputs/apk/release/ClaHome-release.apk`, 2,499,156 bytes (budget 4 MiB). `ManifestPolicyTest` re-run with the release merged manifest present: green. |
| Secret scan | Neither the ntfy topic nor the Spotify client id appears in any tracked or new file, or anywhere in the git history (checked without printing them). |
| Deploy scripts | `bash -n` passes for `deploy/*.sh` and `scripts/*.sh`. shellcheck isn't installed on this machine, so it wasn't run. `aapt2 dump permissions` on the release APK checked against the parser `install.sh` uses. |

**Tests by area:**

| Area | Tests |
| --- | --- |
| ui | 102 |
| car | 100 |
| media | 85 |
| system | 54 (includes the crash guard's `GuardRulesTest`) |
| core | 21 |
| AppGraph smoke | 2 |

## Applied at the merge (requests and cross-area wiring)

| Item | Where |
| --- | --- |
| G4: the HOME delegate ignores the KEYCODE_HOME the stock launcher injects | `system/HomeActivityDelegateImpl.kt` (`StockHooks.isInjectedHomeExpected`). Test: `SystemAndroidTest.theHomeKeyTheStockLauncherInjectsKeepsThePage`. (The car's `PageKeeper` "second guard" was removed in the review fixes: it could only ever undo a deliberate Home.) |
| B14: the first touch wakes the screen after `main_close_screen` | `HomeActivity.dispatchTouchEvent`: the wake gesture is consumed. |
| One owner for stock screens and screen off | The car's `StockLauncherImpl` primes, guards HOME and fronts the stock screens; `main_instrument` was added to its stock-screen set. `SystemControlsImpl.openStockScreen` / `screenOff` add their own fronting and key-wake only when the stock launcher isn't the car's, so nothing is done twice. Test: `SystemAndroidTest.withTheCarStockLauncherStockScreensAndScreenOffAreHandledOnce`. |
| B12: CarPlay tile through `SystemControls` | `isCarPlayAvailable()` / `openCarPlay()` (records the tap, so an unrequested ZLink auto-launch is sent back). |
| A12/B12 owner decision 2026-11-21: CarPlay opens while moving, like Waze | CarPlay tile `fullScreen = false`. Test: `UiInteractionTest.carPlayOpensWhileMovingLikeWaze`; `apps_moving.png`. |
| H9: SIM data usage in Settings | "SIM data this month" with amber from 80 % and red at 100 %, a bar, and an allowance button (no limit, 5, 10, 20, 50 GB). Collected only while Settings is shown. |
| C6: single "Route from iPhone" feedback | The relay's toast shows only while Home isn't in front; with Home in front, the UI banner shows. |
| E6 / B7: show the new car fields | `CarState.stale`: grey "No signal" pill, dimmed values, Car page status lines. `Climate.on`: "Off" on Home, the Car page and the climate card. `SourceHealth.framesPerSecond`: in diagnostics. |
| A3 / A4 / D3: one formula set | `BlobMotion` and `visualizerEnergy` delegate to `core/MediaMotion.kt`, which media also uses for the colour clamp. |
| D6 / B10: Bluetooth audio as a Media source | `isBluetoothSource` accepts `Packages.BT_AUDIO`; for BT, no times and no seek thumb (BT reports no position). |
| D4: "This car in Spotify Connect" picker | Spotify account page, parked and signed in only: Automatic plus up to 5 devices, pin on tap, Refresh, knob-focusable. A failed device fetch shows an empty list instead of crashing Home. |
| Handoff reason wording | `reasonText()` ("car on", "screen on", ...). |
| Duplicate handoff triggers | `CarCoreService` no longer fires `NETWORK_UP` on MCU wake and screen on: the media area's `HandoffTriggers` already fires `CAR_WAKE` and `SCREEN_ON` for those (the scheduler collapsed the doubles, but diagnostics showed the wrong reason). |
| `LogcatReader` cancellation | The logcat process is destroyed as soon as the reader is cancelled (a sibling coroutine), not after the next log line. |
| Lint `ChromeOsAbiSupport` | Disabled with a reason: the APK is ARM-only on purpose. |
| `docs/CONTRACTS.md` | Documents `StockHooks`, `MediaMotion`, `SendToCarRelay`, `SystemControls`, `DataUsage`, the new `CarState`/`Climate`/`SourceHealth` fields, `Packages.BT_AUDIO`, `ConnectDevice` and the picker methods, moving hysteresis, the single stock-screen path and the network security config. |

**Declined:**

| Request | Why |
| --- | --- |
| system → UI: route Sound, Brightness, Mercedes settings, Open phone and the BT source through `systemControls.openStockScreen` | One path, not two. The car's `StockLauncher` already primes the stock Launcher, guards the injected HOME and fronts the stock screen. The UI keeps calling `graph.stockLauncher`. |
| system → UI: screen off through `systemControls.screenOff()` | Same reason. The car's `StockLauncher` tracks screen off and wakes it on keys, calls, safety alerts, ACC on and (merge) touch. |
| media → car: share the BT analyzer lines instead of a second logcat process | The BT follower is tag-filtered by logd, idle without BT traffic and stops in standby, so J3 holds. Sharing needs a new core contract, plus a replay of the seed so a late subscriber knows the current track. Revisit if the second process ever shows up in `top`. |
| media → UI: a Bluetooth-blue dot on the BT source | A2 keeps colour for status and each app's own brand dot only. |

## Expert review fixes (2026-11-21)

The main changes; `docs/REVIEW.md` lists every finding.

| Area | Change |
| --- | --- |
| Driving state (P0) | `SpeedFusion`: stale CAN speed never counts; GPS (now on whenever the unit is awake) takes over, and overrides a CAN speed stuck at 0 while GPS says > 10 km/h for 5 s; with no fresh source the lockouts hold their last state. The safety banner and the lockouts no longer fail open when the stock log stops. |
| Standby after ACC off | The stock launcher force-stops us at ACC off; the restarted process rebuilds the standby flag from the log seed (and the value saved this boot), so the Spotify handoff, the relay, the animations and the watchdog stay off. The handoff also checks standby itself. |
| Log and broadcast trust | `logcat -v uid`: only system-uid lines count. The MCU ACC broadcasts require a platform signature permission from the sender. ZLink's send-back is rate limited. |
| Log reader | Seed `-t 5000`; seed lines never mark the source healthy and show as stale; restarts replay the gap; late lines are state-only; one bad line can't stop the collector. |
| Stock-launcher watchdog | Only while our Home is in front and parked; gives up after 2 failed launches and says so in diagnostics. |
| Crash loop | `CrashGuard`: 3 crashes in 2 min hand HOME to the stock launcher (which starts its MainService) until a new APK is installed. |
| Waze panel | Every embedded start is verified against the activity stacks (Waze on the main display fails over); expand no longer releases the panel first; Waze is sent back into the panel when it isn't there (back from full screen, crash); rounded corners; strategy picked after the first frame. |
| Overlays | Safety banner and volume pill over Waze/CarPlay full screen (system overlay window). An answered call is a compact, non-modal banner. On Home the knob drives the ringing call card, focus starting on Answer. Volume pill below the expand button. |
| Lockouts (A12) | Apps opened while parked give way to Home once moving; the Settings rows that open the stock settings, the Waze strategy, the SIM allowance and "Open phone" lock while moving; the moving cap always keeps Settings. |
| Glow (A3) | 39 % cap (owner decision); the glow uses its own colours at a visible brightness, and the music card has an opaque base so text stays on a dark tint. |
| UI polish | UK exits never draw as a right turn; the next-turn chip goes back to the map; seek strip 80 px with drag; filled heart; labelled phone call buttons; knob ring 4 px, cleared on touch and after 8 s; the Waze tile keeps its label; climate-off set points grey; obstacle line colour; Send-to-CLA setup steps on screen. |
| Car data honesty | Fuel never comes from this CAN box: the Home card shows the average speed instead, and the goldens use real-car-shaped data. A6/B6/E3 are PARTIAL (hardware). |
| Deploy | `install.sh`: aapt2 mandatory, every permission the device marks privileged must be whitelisted, pushes verified before the reboot, a non-Wi-Fi recovery path confirmed. `bootanim-off.sh` installs its own init file instead of editing `build.prop`. `ManifestPolicyTest` checks the merged manifests. The release build enforces a 4 MiB APK budget. |
| Security | Relay rate limit and replay watermark; sign-in cookies cleared on every exit, main-frame POSTs to other hosts blocked, old WebView refused; topic exactly 32 chars, and a malformed file disables the feature instead of breaking the build; `docs/SECURITY.md`. |

## Still needs the car (DEVICE-VERIFY)

The code is complete and has a runtime fallback, but its behaviour on the unit hasn't been observed:

- **Waze panel:**
  - ActivityView embedding and touch/pinch forwarding on the MT6771 ROM. `install.sh` reports `activities_on_secondary_displays`, and `--multidisplay` adds it.
  - That the landing check reads the activity stacks (`getAllStackInfos`), and that Waze moves to full screen and back into the panel without restarting (`dumpsys package com.waze | grep resizeable`).
  - Whether the embedded panel works without `ACTIVITY_EMBEDDING` (then remove it, `docs/PERMISSIONS.md`).
  - Freeform z-order and tap-to-restore (`--freeform`).
  - The panel hidden off Home, and its bounds re-sent on return.
- **Next-turn chip:** Waze's real notification text.
- **Stock launcher command timings:** 1.5 s prime, 0.9 s before fronting the stock Launcher, 2.5 s HOME guard. Check that the phone, settings and BT music screens really come to the front.
- **Log origin:** that the stock lines show uid 1000 with `logcat -v time -v uid -s listenlogread:D`. Diagnostics says "uid unchecked" if logcat prints no uid, and counts foreign lines.
- **MCU broadcasts:** `dumpsys activity broadcasts` shows `callerUid=1000` for `com.unibroad.mcu.*` (the receivers require a platform permission from the sender; the log carries the same events either way).
- **Standby after ACC off:** after an ignition cycle, diagnostics shows the relay "Paused" and no handoff ran while the unit was in standby.
- **Car data:**
  - 0x36 speed and its rate while driving, and the 0x01 byte. The lockouts and safety alerts depend on them; moving now fuses CAN with GPS and fails closed. If 0x36 stays near 0.4 Hz while driving, blend GPS when the CAN sample is older than 1.5 s.
  - Range and RPM with the engine running.
  - Whether 0x37 (ESP/Sport) ever appears.
  - Radar distance scale and arc orientation.
- **Calls:** call-state lines with a real incoming and outgoing call (the captures contain none), and whether the stock `FloatSystemCallDialog` also appears over our Home (a duplicate call UI). Outside Home the stock call window is the call UI.
- **Overlay window:** the safety banner and the volume pill over freeform Waze and ZLink (z-order).
- **Parked-only guard:** that `getFocusedStackInfo` works on the ROM (logged once if not) and that an app opened while parked gives way to Home when moving.
- **Stock floating ball:** its size and whether it shows over our HOME (owner setup below).
- **Screen off:** a touch must still reach HomeActivity with the backlight off after `main_close_screen`. Check the screen state after an ACC cycle.
- **Volume pill:** the level when audio goes to the car's amp (`STREAM_MUSIC` may not change).
- **Bluetooth audio:** the track-metadata frames from the stock BT module (no capture has them). BT transport only acts while stock BT music holds focus.
- **Visualizer:** real or silent capture on session 0 through the amp relay. The arbiter falls back to the synthetic pattern on its own.
- **Spotify:**
  - Whether the unit appears in Spotify Connect, and under which name. Fallback: pin it in the picker.
  - Sign-in on the unit (K5).
- **Send to CLA:**
  - A live ntfy.sh stream over the SIM and its keepalive (100 s read timeout).
  - The iPhone Shortcut end to end.
  - The QR is scannable on the real screen at 280 px.
- **CarPlay:** whether ZLink auto-launches when the phone connects.
- **SIM data usage:** the `READ_NETWORK_USAGE_HISTORY` grant, and NetworkStatsManager mobile totals.
- **Boot:** whether the MTK boot animation honours `debug.sf.nobootanimation` (H7, prepared, not run). How long the stock launcher flashes at boot.
- **Performance:** cold start, 60 fps, CPU and memory, and the two logcat children (commands in `docs/PERFORMANCE.md`).
- **Deploy guard:** the `pm list permissions -f` output format the privileged-permission check parses.
- **Brightness:** whether the backlight is Android-driven (then a slider replaces the stock path, B14).

## Known limitations

- **`ensureRunning()` briefly shows the stock launcher.** The stock `MainService` (CAN/MCU, BT, radio) is not exported, and only the stock `Launcher` activity starts it. If no live CAN frames arrive within 6 s of boot, CarCoreService starts that activity, waits for frames and returns to Home. The watchdog repeats this at most once per 10 min, only while our Home is in front and the car is parked, and gives up after 2 launches with no frames ("Stock service" line in diagnostics).
- **Overlays outside our activity.** While Waze or another app is full screen, the safety banner and the volume pill show in a small system overlay window; the call is the stock BT call window's. "Route from iPhone" shows as a toast there.
- **The stock floating ball.** The stock MainService shows a system-uid floating button at the left edge (centred: over the rail's Phone icon) whenever the stock Launcher isn't in front. We can't hide a system-uid window, and the stock OS stays as it is: drag it once to the bottom-left corner (owner setup below); it remembers the position.
- **Crash-loop safe mode.** After 3 crashes in 2 minutes, CLA Home hands HOME to the stock launcher (clears its own HOME preference) and stays out of the way until a different APK is installed; `install.sh` re-sets HOME and clears the record. The record is timestamps only, in device-protected storage.
- **Car data depends on the stock launcher's log format.** A firmware update that changes the log lines would blank the car data; the UI then shows "No signal" (or "No data" if nothing was ever decoded). `FallbackCarDataSource` is the plug-in point for a data bridge, which isn't built (E5).
- **Data this car's CAN box doesn't send:**

  | Value | What the CAN box does | Shown as |
  | --- | --- | --- |
  | Fuel level | No field at all | — |
  | Range | 0 with the engine off | — |
  | Gear P | Never reported | Gear row hidden except R |
  | ESP/Sport | No 0x37 frames | Rows hidden |
  | TPMS | Fixed 260 | Unsupported, hidden |

  Trip time and average speed are computed by `car/decode/TripComputer.kt`.
- **If our process restarts in the middle of a call,** the call card appears only at the next BT status line, because replayed lines never start a call.
- **A second logcat child for BT audio** (see Declined). Corrected after the review: on Android 9 both children read the whole main buffer (the tag filter runs inside logcat), about 22 lines/s on this car. Merging them is the next step (`docs/PERFORMANCE.md`).
- **Speed updates about every 2.5 s** from 0x36 in the parked captures; GPS fills in when CAN is stale or stuck at 0.
- **The clock** follows the system 12/24 h setting.
- **Send to CLA needs a provisioning step.** Until `deploy/provision-ntfy.sh` (or `install.sh` step 6) has put a valid
  topic on the unit, the relay is DISABLED ("Not set up: run deploy/provision-ntfy.sh") and Settings shows no QR. The
  relay reads the topic at app start and on every wake, so a newly provisioned or rotated topic takes effect after the
  script's app restart (or a screen off/on), without a reinstall.

## Owner questions

None open.

Resolved by the owner on 2026-11-21:

1. **Token storage:** keep the Android Keystore AES-256-GCM wrapper (`media/spotify/TokenStore.kt`) instead of the
   deprecated `EncryptedSharedPreferences`; the security is equivalent (D4, `docs/SECURITY.md`).
2. **Fuel on the car card:** this car's CAN box never reports fuel, so the Home car card shows the average speed in the
   fuel slot (B6).
3. **"Open phone" while moving:** the stock phone screen (dialpad, contacts) stays locked while moving, except during
   a call; calls work from the wheel and the call card (A12).
4. **Where the ntfy topic lives:** not in the APK. It is provisioned at deploy time into the app's private
   device-protected storage and read at runtime (C6 "Secret"). Done on `feat/ntfy-provision`: the build no longer
   reads `~/.config/cla-home/ntfy_topic` and `BuildConfig.NTFY_TOPIC` is gone; `deploy/install.sh` (step 6) and
   `deploy/provision-ntfy.sh` write it through adb's stdin (app uid, mode 600); `NtfyTopicStore` reads it at start and
   on every wake. The release and debug APKs (every zip entry) and the R8 mapping were checked not to contain it
   (`docs/SEND-TO-CAR.md` section 1, `docs/SECURITY.md`).

Also resolved and applied on 2026-11-21: CarPlay may open while moving (A12/B12); the volume pill may overlap the
map's right edge (B8/G3); the glow cap is 39 % (A3).

## Owner setup on the unit (DEVICE-STAGE)

- **iPhone hotspot as a fallback network (H4):** once, with the iPhone's Personal Hotspot on, open Android's Wi-Fi settings on the unit and join it (and make sure home Wi-Fi is saved too). From then on Android joins whichever is in range and stops using SIM data; the Home status line shows "Hotspot".
- **Stock floating ball:** drag it once to the bottom-left corner, below the Apps icon. It keeps that position.
- **Spotify sign-in (K5):** update Android System WebView from the Play Store first; the sign-in refuses versions older than Chromium 80.

## Device-level risks for the owner

`docs/SECURITY.md` has the details and the recommendations (I5, K8). In short:
- **Root adbd on Wi-Fi, port 5678, no authentication.** Anyone on the same network (home Wi-Fi, the iPhone hotspot) gets root on the unit, even while driving. Keep network adb off except during a deploy.
- **Public AOSP test platform key.** Any APK signed with the public test key gets platform-level trust on this unit. Install only APKs you built.
- **`READ_LOGS`** gives CLA Home every app's log. The phonebook lines the BT module logs are parsed into memory to name callers; they are never stored or logged by us.
- **The ntfy topic** protects "Send to CLA". It is no longer in the APK: it sits in the app's private storage (app uid, mode 600), which other apps can't read but root (and so the open root adb) can, and provisioning sends it over adb (unencrypted over Wi-Fi: use USB or a trusted network). Anyone who learns it can send a route (never a URL to open, and at most one per 30 s). Rotation needs no rebuild: `docs/SEND-TO-CAR.md` section 7.
- The Spotify client id is compiled into BuildConfig. It is a public PKCE client id, kept out of git and logs.

## How to deploy (scripts written, NOT run)

1. Build on the Mac:
   ```sh
   scripts/gradle-locked.sh clean assembleDebug testDebugUnitTest lintDebug assembleRelease --console=plain
   ```
   Release output: `app/build/outputs/apk/release/ClaHome-release.apk`, platform-signed and verified.
2. With the car parked and the ignition on, from the repo root:
   ```sh
   ANDROID_SERIAL=192.168.100.15:5678 deploy/install.sh --dry-run   # see every change first
   ANDROID_SERIAL=192.168.100.15:5678 deploy/install.sh             # add --freeform / --multidisplay for the Waze fallbacks
   ```
   The script:
   - Checks the signer, the privapp whitelist and the device.
   - Backs up to `deploy/backups/<time>-install/`.
   - Pushes the priv-app and the whitelist.
   - Unhides ZLink (unless `--keep-zlink-hidden`).
   - Reboots.
   - Provisions the Send-to-CLA topic from `~/.config/cla-home/ntfy_topic` (`deploy/provision-ntfy.sh`; through adb's stdin, never printed). Re-run that script alone to provision a new or rotated topic.
   - Grants the runtime permissions and notification access.
   - Sets CLA Home as HOME.

   It never disables or uninstalls the stock launcher.
3. Check Apps → Settings → About and diagnostics: "Car data" should say `logcat ok` with a frame rate, and "CAN box" should show a version. Then run the on-device measurements in `docs/PERFORMANCE.md`.
4. To undo:
   ```sh
   ANDROID_SERIAL=192.168.100.15:5678 deploy/rollback.sh [--backup deploy/backups/<time>-install]
   ```
   It restores the stock HOME and the keep-awake settings, removes our files and reboots.
5. Last, and only with the owner: `deploy/bootanim-off.sh` (undo with `deploy/bootanim-restore.sh`).
