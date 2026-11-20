# CLA Home: status (integration, 2026-11-20)

## How this build came together

The four builder branches (`ui`, `car`, `media`, `system`) produced no results and no branches, so there was nothing to merge. The integrator implemented all four areas on `main`, following `docs/SPEC.md`, `docs/DESIGN.md` and `docs/CONTRACTS.md`.

`docs/requests/` held only its README: no requests were filed, so none were applied or rejected. Contract and build changes made during integration are listed below.

| Gate | Result |
| --- | --- |
| `./gradlew clean assembleDebug testDebugUnitTest lintDebug` | green. 101 JVM tests (including 13 screenshot tests), lint: no issues |
| `./gradlew assembleRelease` | green. R8, then `signReleaseWithPlatformKey` verified the only signer is SHA-1 `27196e386b875e76adf700e7ea84e4c6eee33dfa`. Output `app/build/outputs/apk/release/ClaHome-release.apk` (2.08 MB) |
| `./gradlew recordRoborazziDebug` | 14 goldens in `app/src/test/screenshots/` (core harness + 13 UI screens/overlays) |

Nothing was installed on, pushed to or run on the head unit.

## Implemented

### Car (`app/src/main/java/app/clahome/car/`)

- **Log reader**:
  - One tag-filtered `logcat -b main` child process. It seeds from the buffer, follows live, and restarts with backoff.
  - It skips seeded lines for actions and reports its health.
- **CAN decoder**:
  - A port of `CanboxParse.canProtocol` (non-Smartpie path), including the checksum.
  - It handles 0x01 base, 0x03 climate, 0x04/0x05 radar, 0x06 doors/belt/boot/bonnet, 0x07/0x36 speed and RPM, 0x12 original screen, 0x35 lights/handbrake/range/outside temp/odometer, 0x37 ESP/sport and 0x7F version.
  - Values the stock UI treats as invalid become null.
- **Decoded-line fallback**:
  - It parses the `onCarBaseInfo`, `onCarRunningInfo`, `onAirInfo`, `onOriginalCarView`, `onShowOrHideCarLayer`, `onHandleIdriver`, `onWakeUp`, `onEnterStandbyMode` and `onCanboxInfo` lines.
  - Raw frames win per category; decoded lines are used only after 5 s without raw frames.
- **Tests against the real captures**:
  - Ground truth (29.0–29.5 °C, 0 km/h, handbrake on, low beam on, odometer 70,129 km, TPMS unsupported).
  - Every frame's checksum.
  - The door timeline (front-left = passenger open until 16:49:00, driver's door 16:47:17–16:47:23).
  - The original-screen switch, and all knob and wheel keys.
- **Input**:
  - Keys come from the decoded `onHandleIdriver` lines.
  - The `InputMapper` is page-, call- and visibility-aware, with at most one track skip per 500 ms. The fast spin in the capture yields 2 skips.
  - The HomeActivity delegate swallows the stock launcher's injected DPAD/BACK duplicates while the log is healthy.
- **Calls**:
  - From the BT module log: ringing, dialing, active and ended, plus the caller name from phonebook lines and the connected phone's name. They are not logged by us.
  - Missed, incoming and outgoing calls are kept for this trip.
  - **Answer and hang up work through the stock BluetoothService** (`com.unibroad.voiceassistant.analyticCmd`, cmd 1015, found in the decompiled code).
- **Driving state**: CAN speed with a GPS fallback (GPS is only active while CAN gives no speed). Moving is > 5 km/h; night is low beam.
- **Overlay producers**:
  - Safety alert while moving (doors, boot, bonnet, belt, handbrake).
  - Low-tyre warning (only if TPMS is ever real).
  - "Lights on, engine off" after 2 min.
  - Climate card on change.
  - Volume pill on VOL/MUTE.
- **Stock launcher**:
  - Package-targeted `changeMenu` commands.
  - `ensureRunning()` (see Known limitations).
  - Stock MCU/ZLink events come from both a runtime receiver and the log; untrusted extras are bounded and parsed only as tokens.

### Media (`media/`)

- **Now playing** from `MediaSessionManager`: the playing session wins. It includes art, palette colours clamped so the tint behind text stays ≤ 0.06 luminance, the queue (up to 4), and custom actions for shuffle/repeat/like where the app exposes them.
- **Transport** via the session's transport controls, with media-key fallback; commands run off the main thread.
- **Visualizer** on session 0, with FFT → 64 log bands. It falls back to synthetic bars if the Visualizer is unavailable or stays silent for 3 s while playing.
- **Spotify handoff**:
  - Authorization Code + PKCE in a locked-down WebView: top-level navigation only to `accounts.spotify.com`, no file/content access, no JS bridge, catches `clahome://callback` itself, hidden while moving.
  - Tokens are in an Android Keystore AES-256-GCM wrapper, with automatic refresh and one retry on 401.
  - The decision engine follows the SPEC steps: back off on 429, give up quietly on 401/404. It is tested with a fake API, and the HTTP layer is tested with MockWebServer.
  - Spotify on the unit is started by binding its MediaBrowserService (no UI).
  - "Continued from iPhone" shows for 4 s.

### System (`system/`)

- **CarCoreService**:
  - Foreground with a minimal-importance notification.
  - Keeps the pipeline alive and runs the stock-launcher watchdog.
  - Fires the Spotify triggers: first validated network (BOOT, then NETWORK_UP), an Apple USB device (0x05AC), an Android-Bluetooth phone ACL connect, and a phone connecting to the stock BT module.
- **BootReceiver** starts the service once the user is unlocked.
- **HomeActivityDelegate**: keep-screen-on, immersive, swallows injected duplicate keys, nav-bar BACK means page back, a HOME re-press goes to Home.
- **Connectivity row**: SIM generation and bars, Wi-Fi bars, iPhone hotspot detection (172.20.10.0/28 or the SSID), the phone name from the BT module. Callback-driven, only while shown.
- **Weather**: Open-Meteo by last known location (rounded to about 1 km), 30 min refresh while visible, cached, offline-safe. The car's outside temperature wins on the card.
- **Waze host**:
  - ActivityView by reflection, then freeform, then tile.
  - Selectable at runtime (Apps → Settings → About and diagnostics); the choice is persisted.
  - Logs which strategy worked. The panel view survives page changes, so Waze isn't relaunched.
- **Next-turn chip** from Waze's ongoing notification (NotificationListenerService). It is a heuristic parser.
- **Deploy scripts**: `deploy/install.sh` and `deploy/rollback.sh` (written, **not run**).

### UI (`ui/`)

- All pages from DESIGN.md, built pixel for pixel in physical px:
  - Home: time and weather card, car card, music card with visualiser, Waze panel with the expand button.
  - Media: sources, now playing, up next with the next-turn chip.
  - Car: outline, status lines, camera views, original screen, trip grid, status grid with unreported rows hidden.
  - Phone: open phone, active call, recent calls.
  - Apps: tiles that lock while moving, except Waze.
  - Settings, with About and diagnostics, and the Spotify account page.
- The rail sits on the left, with the clock on non-Home pages. The background has speed-reactive blobs.
- Night mode: art at 70 %, glow ≤ 0.15, whites #E0E0E0.
- 200 ms page fades.
- Overlays: call card (dims x < 1168 only), safety banner, warning with dismiss, climate card, volume pill.
- Console-knob focus with a ring: turn = move, press = activate, slide = rail, BACK/HOME.

## Contract and build changes made at integration

| Change | Why |
| --- | --- |
| `CarState.espOff`, `CarState.sport` (nullable) | DESIGN's status card has ESP and Sport rows, "hidden when the car doesn't report them" (CAN 0x37). |
| Removed `androidx.security:security-crypto` (and Tink) | Deprecated as a whole in 1.1.0. Tink broke R8 (missing Error Prone annotations) and is the biggest dependency. Replaced by `KeystoreTokenStore` (SPEC allows "a Keystore AES-GCM wrapper"). |
| Removed `REAL_GET_TASKS` and `SYSTEM_ALERT_WINDOW` (manifest, privapp XML, PERMISSIONS.md) | Unused by the integrated code: least privilege. Re-add if overlays must draw above other apps. |
| `abiFilters arm64-v8a, armeabi-v7a` | Drops unused x86 native copies from the APK. |
| CONTRACTS.md | Documents the input source, the answer/hang-up path, `ensureRunning()`, the Keystore token store and the new fields. |
| `.gitignore`: `deploy/backups/` | `install.sh` writes device backups there. |

## Stubbed, heuristic or unverified (needs the car)

- **Waze ActivityView** is implemented against the AOSP 9 API (no `StateCallback`; the start is retried until the virtual display is ready), but it has not run on the unit.
  - It needs `FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS`/multi-display support on this ROM.
  - If it fails, the host falls back to the freeform window, then the tile, and logs why.
- **The freeform fallback** launches Waze into the panel bounds. Off Home, it hides Waze by bringing our Home above the freeform stack, rather than resizing the task. Best effort.
- **The next-turn chip** depends on Waze's notification text format, which hasn't been seen on the car. Lines without a distance are ignored.
- **Spotify device match**:
  - It uses `Build.MODEL`, an optional name hint (`spotify_handoff` prefs, key `device_name_hint`), the remembered device id, then "Android" + type.
  - Whether binding Spotify's MediaBrowserService is enough to make the unit appear in Connect is unverified.
- **The volume pill value** reads Android's `STREAM_MUSIC`. If the stock launcher routes volume through the MCU/amp, the number may not move; the pill still appears.
- **Data this car's CAN box doesn't send**:
  - Range: 0, shown as "—".
  - Fuel consumption and average speed: Smartpie-only fields.
  - Fuel level: no field at all.
  - Gear P: `iInP` is always false, so the Gear row is hidden except R.
  - ESP/Sport: no 0x37 frames, so the rows are hidden.
  - TPMS: fixed 260, so unsupported.
- **Trip time** is our own: minutes since the first frame of this boot or the last ACC wake.
- **Brightness and Sound** open the stock Mercedes settings (`main_setting`). There is no in-app control yet.
- **Recent calls** are in memory for the current trip only. There is no phonebook UI.
- **Radar** is decoded but not shown. The car clock (0x08) is not used.
- **SPEECH key** is unused; the stock launcher flips to the original screen on it (SPEC: don't fight it).

## Known limitations

- **`ensureRunning()` briefly shows the stock launcher.**
  - The stock `MainService` (CAN/MCU, BT, radio) is not exported, and only the stock `Launcher` activity starts it.
  - After boot, if no CAN frames appear within 6 s, CarCoreService starts that activity, waits for frames (≤ 6 s) and returns to our Home: a visible flash at boot.
  - The watchdog repeats this at most once per 10 min if the log goes silent while awake.
- **Overlays draw only inside our activity.** While Waze or another app is full screen, safety alerts and the call card aren't visible. The stock call UI still works.
- **The volume pill at the right edge covers 104 px of the Waze panel for 1.5 s.** That is the owner-approved DESIGN position; it conflicts with SPEC §7's "never cover the Waze panel". It's flagged here for the owner to decide.
- **Car data depends on the stock launcher's log format.** A firmware update that changes the log lines would blank the car data; the diagnostics show "stale"/"error". The data-bridge fallback is designed for (`LineSource`/`CarDataSource`) but not built.
- **The clock** follows the system 12/24 h setting.

## Device-level risks for the owner

- **Root adbd on Wi-Fi, port 5678, no authentication.** Anyone on the same network (home Wi-Fi, the iPhone hotspot) gets root on the unit. Disable network adb or firewall it when not deploying.
- **Public AOSP test platform key.** Any APK signed with the public test key gets platform-level trust on this unit, including `signature` permissions and system-uid sharing. Install only APKs you built.
- **`READ_LOGS`** gives CLA Home every app's log. The phonebook lines the BT module logs are parsed into memory to name callers and are never stored or logged by us.
- The Spotify client id is compiled into BuildConfig. It is a public PKCE client id, kept out of git and logs.

## How to deploy (scripts written, NOT run)

1. Build on the Mac:
   ```sh
   export ANDROID_HOME=/Users/bhavish/Library/Android/sdk
   export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-20.jdk/Contents/Home
   ./gradlew clean assembleDebug testDebugUnitTest lintDebug assembleRelease
   ```
   Release output: `app/build/outputs/apk/release/ClaHome-release.apk`, platform-signed and verified.
2. With the car parked and ignition on, from the repo root:
   ```sh
   deploy/install.sh                 # add --freeform for the Waze window fallback, --unhide-zlink for CarPlay
   ```
   The script:
   - Checks the signer and that the target is the Android 9 unit (`ANDROID_SERIAL=192.168.100.15:5678`, another device is attached).
   - Backs up the current HOME, the disabled packages and the freeform setting to `deploy/backups/<time>/`.
   - Remounts `/system` and pushes the APK to `/system/priv-app/ClaHome/` and the whitelist to `/system/etc/permissions/`.
   - Reboots.
   - Grants the runtime permissions and notification access.
   - Sets `app.clahome/.HomeActivity` as HOME.

   It never disables or uninstalls the stock launcher.
3. Check: Apps → Settings → About and diagnostics should show "Car data (logcat) ok" and a CAN box version. Then run the on-device measurements in `docs/PERFORMANCE.md`.
4. To undo:
   ```sh
   deploy/rollback.sh [--backup deploy/backups/<time>]
   ```
   It sets the stock launcher back as HOME, removes our files and reboots.
