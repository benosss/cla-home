# CLA Home: status (merge of the audited areas, 2026-11-21)

`docs/COVERAGE.md` has the per-requirement table: every REQUIREMENTS ID with its status and evidence. This file covers how the build got here, what was verified, what still needs the car, and the open questions for the owner.

## How this build came together

1. **Integration (2026-11-20).** One agent wrote all four areas on `main` under an "essentials only" instruction (commit `93e6071`). The result had gaps and shortcuts.
2. **Audit (2026-11-20/21).** Four area agents each audited their area against `docs/REQUIREMENTS.md`, filled the gaps and fixed bugs on their own branch:
   - `audit/system` (139 tests)
   - `audit/car` (154 tests)
   - `audit/media` (161 tests)
   - `audit/ui` (153 tests)
3. **Merge (2026-11-21).** The branches were merged into `main` in the order system, car, media, ui (merge commits `0176986`, `f0abd36`, `395c492`, `0fb89ca`). The cross-area requests were then applied (below), and one new owner decision was put in: CarPlay can open while moving (A12/B12).

Nothing was installed on, pushed to or run on the head unit. The deploy scripts were not run.

## Gates (run on the merged tree)

| Gate | Result |
| --- | --- |
| `scripts/gradle-locked.sh clean assembleDebug testDebugUnitTest lintDebug` | Green. 325 JVM tests, 0 failures, 0 skipped (37 of them are screenshot tests). Lint: no issues (0 errors, 0 warnings). |
| `scripts/gradle-locked.sh recordRoborazziDebug` | 38 goldens in `app/src/test/screenshots/` (core harness + 37 UI). Every one was viewed at the merge. |
| `scripts/gradle-locked.sh assembleRelease` | Green: R8 and lint-vital, then `signReleaseWithPlatformKey`. Signer SHA-1 `27196e386b875e76adf700e7ea84e4c6eee33dfa`, confirmed again with `apksigner verify --print-certs`. `app/build/outputs/apk/release/ClaHome-release.apk`, 2,450,004 bytes. |
| Secret scan | Neither the ntfy topic nor the Spotify client id appears in any tracked or new file, or anywhere in the git history (checked without printing them). |
| Deploy scripts | `bash -n` passes for `deploy/*.sh` and `scripts/*.sh`. shellcheck isn't installed on this machine, so it wasn't run. |

**Tests by area:**

| Area | Tests |
| --- | --- |
| ui | 92 |
| car | 84 |
| media | 82 |
| system | 44 |
| core | 21 |
| AppGraph smoke | 2 |

## Applied at the merge (requests and cross-area wiring)

| Item | Where |
| --- | --- |
| G4: the HOME delegate ignores the KEYCODE_HOME the stock launcher injects | `system/HomeActivityDelegateImpl.kt` (`StockHooks.isInjectedHomeExpected`). Test: `SystemAndroidTest.theHomeKeyTheStockLauncherInjectsKeepsThePage`. The car's `PageKeeper` stays as a second guard. |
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

## Still needs the car (DEVICE-VERIFY)

The code is complete and has a runtime fallback, but its behaviour on the unit hasn't been observed:

- **Waze panel:**
  - ActivityView embedding and touch/pinch forwarding on the MT6771 ROM. `install.sh` reports `activities_on_secondary_displays`, and `--multidisplay` adds it.
  - Freeform z-order and tap-to-restore (`--freeform`).
  - The panel hidden off Home, and its bounds re-sent on return.
- **Next-turn chip:** Waze's real notification text.
- **Stock launcher command timings:** 1.5 s prime, 0.9 s before fronting the stock Launcher, 2.5 s HOME guard. Check that the phone, settings and BT music screens really come to the front.
- **Car data:**
  - 0x36 speed and the 0x01 byte while driving. The lockouts and safety alerts depend on them; moving uses hysteresis.
  - Range and RPM with the engine running.
  - Whether 0x37 (ESP/Sport) ever appears.
  - Radar distance scale and arc orientation.
- **Calls:** call-state lines with a real incoming and outgoing call. The captures contain none.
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
- **Performance:** cold start, 60 fps, CPU and memory (commands in `docs/PERFORMANCE.md`).

## Known limitations

- **`ensureRunning()` briefly shows the stock launcher.** The stock `MainService` (CAN/MCU, BT, radio) is not exported, and only the stock `Launcher` activity starts it. If no CAN frames arrive within 6 s of boot, CarCoreService starts that activity, waits for frames and returns to Home. The watchdog repeats this at most once per 10 min if the log goes silent while awake.
- **Overlays draw only inside our activity.** While Waze or another app is full screen, safety alerts and the call card aren't visible; the stock call UI still works. "Route from iPhone" shows as a toast there.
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
- **A second logcat child for BT audio** (see Declined).
- **The clock** follows the system 12/24 h setting.

## Owner questions

1. **Glow:** REQUIREMENTS A3 keeps the 35 % cap (25 % parked, 35 % at speed) until you compare it with DESIGN's 42–60 % curve in the car. The code has one constant (`MediaMotion.MAX_GLOW`) and one curve.
2. **Token storage:** D4 names `EncryptedSharedPreferences`. The build uses an Android Keystore AES-256-GCM wrapper instead (`media/spotify/TokenStore.kt`), because the androidx class is deprecated and pulls in Tink. SPEC section 5 allows it. Say if the literal class matters.

Resolved by the owner on 2026-11-21, and applied: CarPlay may open while moving (A12/B12); the volume pill may overlap the map's right edge (B8/G3).

## Device-level risks for the owner

- **Root adbd on Wi-Fi, port 5678, no authentication.** Anyone on the same network (home Wi-Fi, the iPhone hotspot) gets root on the unit. Disable network adb or firewall it when not deploying.
- **Public AOSP test platform key.** Any APK signed with the public test key gets platform-level trust on this unit. Install only APKs you built.
- **`READ_LOGS`** gives CLA Home every app's log. The phonebook lines the BT module logs are parsed into memory to name callers; they are never stored or logged by us.
- **The ntfy topic is the only secret protecting "Send to CLA".** Anyone who learns it can send a route (never a URL to open). Rotation is described in `docs/SEND-TO-CAR.md` section 7.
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
