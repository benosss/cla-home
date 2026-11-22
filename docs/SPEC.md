# CLA Home: build spec

A custom Android homescreen for an aftermarket head unit in a right-hand-drive Mercedes CLA 180 (W117).
The visual spec is in `docs/DESIGN.md`. This file holds the platform facts, integration points and decisions.
Everything here was verified on the real car on 2026-11-20 unless marked *unverified*.

## 1. Target device

| Item | Value |
| --- | --- |
| SoC / RAM | MediaTek MT6771 (Helio P70), 8 GB |
| Android | 9 (SDK 28). The settings screen claims "11", but that's fake. |
| Display | 1920×720 px, density 240 (1 dp = 1.5 px). Landscape only. |
| Build | `user/test-keys`, `ro.secure=0`, `ro.debuggable=1`, SELinux permissive |
| Platform signing cert | AOSP public **test** platform key, SHA-1 `27196e386b875e76adf700e7ea84e4c6eee33dfa` |
| Key files (host only, NEVER commit or copy into the repo) | `~/.config/cla-home/keys/platform.pk8`, `~/.config/cla-home/keys/platform.x509.pem` |
| ADB | `192.168.100.15:5678` over Wi-Fi, adbd runs as root. **Another adb device is attached, so always set `ANDROID_SERIAL=192.168.100.15:5678`.** |
| Power | Each ignition-on is a COLD BOOT (long boot animation). There's also an ACC wake path in the stock launcher. |
| Internet | SIM (operator "myt", HSPA+/LTE, mobile data ON) by default. Home Wi-Fi when in range. The iPhone hotspot is a fallback. |

**Workflow agents must NOT install, push or change anything on the device.** On-device deployment is done later by a human-supervised step. Read-only `adb shell` inspection is fine only if a step explicitly says so.

## 2. Stock system (keep it working; never uninstall or disable it)

- **Stock launcher:** `com.touchus.benchilauncher` (`/system/app/BenzLauncher`, `sharedUserId=android.uid.system`, signed with the same test platform key).
  - Its `MainService` runs the MCU/CAN serial link (`/dev/ttyS0`), audio relay, radio and the Bluetooth service for the RDA BT module (`blink` daemon on `/dev/ttyS1`).
  - It is NOT a persistent process. Our app becomes the default HOME, so we must make sure the stock process and its `MainService` still start at boot and stay alive. Verify the approach from the decompiled code.
  - Option: send an explicit broadcast to its exported `ChangeMenuReceiver` (action `com.unibroad.menu.changeMenu`) to start the process. Check `LauncherApplication.onCreate` to confirm it starts `MainService`.
- **Decompiled source (read-only reference):** `reference/stock-firmware/launcher/jadx/sources/ (local only, git-ignored)`. Key classes:
  - `com/touchus/benchilauncher/MainService.java`: `handleKey` around L3554; `CANListenner.onHandleIdriver`; `wakeUpFromAcc` ~L1593; `enterAcc` ~L1554
  - `com/backaudio/android/driver/can/CanboxParse.java`: raw CAN-box frame decoding, the source of truth for our decoder
  - `com/backaudio/android/driver/beans/*.java` (CarBaseInfo, CarRunInfo, AirInfo, CarRadarInfo, SCarPanelInfo)
  - `com/backaudio/android/driver/bluetooth/BluetoothProtocolAnalyzer2.java` and `bluetooth/bc8mpprotocol/*`: the BT module protocol (calls, phonebook, media)
  - `com/touchus/publicutils/utils/ZlinkManager.java`: CarPlay (ZLink) broadcasts
  - `com/touchus/benchilauncher/receiver/ChangeMenuReceiver.java` and `com/touchus/publicutils/sysconst/VoiceAssistantConst.java`: remote-control commands
- **Remote-control commands** (exported, no permission): broadcast action `com.unibroad.menu.changeMenu` with string extra `pos`:
  - `main_original` / `main_radio`: show the car's original Audio 20 screen
  - `main_phone`, `media_bluetoothmusic`, `main_instrument`, `main_setting`
  - `open360`, `360left`, `360right`, `360back`, `360qian` (front), `close360`
  - `main_close_screen`, `main_open_screen`
- **MCU broadcasts:** `com.unibroad.mcu.wakeUp` (ACC on) and `com.unibroad.mcu.enterStandbyMode` (ACC off).
- **CarPlay = ZLink 5.2.2** (`com.zjinnova.zlink`). It is currently `pm hide`-den (a later deployment step unhides it).
  - Status broadcast action `com.zjinnova.zlink`, extras `status` (CONNECTED / DISCONNECT / ENTER / EXIT / MAIN_PAGE_SHOW / MAIN_PAGE_HIDDEN) and `phoneMode` (`carplay_wired`, `carplay_wireless`, …).
  - Commands are sent with the same action, extras `command=REQ_SPEC_FUNC_CMD` and int `specFuncCode`: 1504 = Maps, 1507 = Now Playing, 1500 = Siri.
- **Reverse camera** is a HARDWARE layer switched by the MCU (`ECarLayer.REVERSE` etc.), drawn above Android. Our UI never needs to draw it and can't cover it. Optionally duck or pause our visuals while `onOriginalCarView`/reverse is active.
- **Apps on the unit:** Waze `com.waze`, Spotify `com.spotify.music`, YT Music `com.google.android.apps.youtube.music`, Google Maps, Play Store, ZLink (hidden).
  - 20 bloat apps were disabled with `pm disable-user`: dialer, mms, contacts, browser, gallery, music, Google app, YouTube, email, calendar, TXZ voice, Baidu…
  - So there is no Android dialer and no Android contacts app; calls go through the stock BT service.

## 3. Car data source: the stock launcher's logcat (zero modification of the stock OS)

The stock launcher logs every raw frame from the CAN box, its decoded callbacks and the raw BT-module traffic. Our app reads logcat (system app with `READ_LOGS`) and decodes it itself.

Real captures from the car are in `docs/fixtures/logs/`:

| File | Contents |
| --- | --- |
| `raw-can-bt-session.log` | 7k lines: raw canbox frames, MCU frames, BT analyzer lines, decoded `listenlogread` callbacks |
| `wheel-doors-session.log` | Decoded callbacks while the driver pressed the right-spoke buttons and opened/closed doors |
| `knob-session.log` | Decoded callbacks while the driver used the console knob |

Line formats (`-v time`):

```
11-20 17:05:39.870 D/listenlogread( 2099): <<<onHandleIdriver		EIdriverEnum--UP;	EBtnStateEnum--BTN_UP
11-20 16:43:57.547 D/listenlogread( 2099): <<<onCarBaseInfo		CarBaseInfo--CarBaseInfo [iDistantLightOpen=false, iPowerOn=false, iAccOpen=true, iBrake=true, iNearLightOpen=true, iInP=false, iInRevering=false, iRightBackOpen=false, iLeftBackOpen=false, iRightFrontOpen=false, iLeftFrontOpen=true, iSafetyBelt=true, iFootBrake=false, iFront=false, iBack=false, iLightValue=0, foglight=false, iFlash=false, ichange=false, psi_fl=260, psi_fr=260, psi_rl=260, psi_rr=260]
11-20 16:45:14.683 D/listenlogread( 2099): <<<onOriginalCarView:	source--RADIO;	iOriginal--false,source == EControlSource.AUX = false
… D/driverlog_canbox(…): canboxParse:[2e350b020100003fff8b000ab370c6]com.touchus…MainService$CANListenner@a52ea01
… D/com.backaudio.android.driver.can.CanboxParse(…): canbox:recv:<[aa551201502e…]>
```

- **Raw frame payload** = the hex after `canboxParse:[`. `buffer[0]=0x2e`; `buffer[1]` is the frame type. Port the exact decoding from `CanboxParse.java` for the CLA protocol path (the `switch (buffer[1])` at ~L170) and write unit tests against the fixtures.

| Type | Meaning | Analyzer |
| --- | --- | --- |
| 0x01 | Car base info: doors, lights, handbrake, belt, P/R, TPMS | `analyzeCarBasePro` |
| 0x02 | Steering-wheel and console-knob keys | `analyzeIdriverPro` |
| 0x03 | Climate | `analyzeAirInfo` |
| 0x04 / 0x05 | Parking radar | |
| 0x08 | Car clock | |
| 0x12 | Original-car view / source | |
| 0x35 | Running info: speed, avg speed, mileage/range, fuel consumption, outside temp, RPM, odometer | `analyzeCarRunningInfoPro` |
| 0x36 / 0x37 | See the switch | |
| 0x7f | CAN-box version string | |

- **Ground truth for decoder tests:** around 16:37–17:08 the cluster showed outside temp **29.0 °C**, speed **0 km/h**, gear **P**, fuel about **½**, handbrake ON, low beam ON. The doors in `wheel-doors-session.log`: front-left (passenger in RHD) open until 16:49:00; front-right (driver) opened 16:47:17 and closed 16:47:23.
- **TPMS:** all four read a fixed 260, so treat TPMS as *unsupported* unless values ever differ.
- **Decoded `<<<onCarBaseInfo` arrives about every 2.2 s.** Raw frames are more frequent. Prefer raw frames; fall back to the decoded lines.
- **Logcat reading:** keep it cheap. Use a filtered reader (e.g. `logcat -v time -s listenlogread:D driverlog_canbox:D com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:*`, or tag filters) on a background thread. Parse incrementally and auto-restart if the process dies. Start with `-T 1` or a short `-d` dump to seed state at boot.
- **Call state:** derive it from the BT analyzer lines and the bc8mp protocol in the decompiled code (incoming / outgoing / active / ended, caller number and name if present). If that can't be done reliably, document it and fall back to "no call info" (the wheel Answer/Hang-up still work through the stock service).
- **Fallback if logs ever become unavailable** (the "data bridge"): a smali patch to the stock launcher that rebroadcasts the callbacks. Out of scope for this build; just design the data layer so a second source can be plugged in (interface + implementation per source).

## 4. Inputs (verified on the car)

Every steering-wheel and console-knob event is logged as `<<<onHandleIdriver EIdriverEnum--X; EBtnStateEnum--Y`. The stock launcher ALSO injects some of them as Android KeyEvents into the foreground app: turn and slide left both become DPAD_LEFT (21), right becomes 22, up 19, down 20, press 23, BACK 4, HOME 3. **Use the log to tell them apart; ignore the duplicated DPAD KeyEvents for those actions.**

| Physical | Log enum | Our action |
| --- | --- | --- |
| Wheel Answer (right spoke) | `PICK_UP` (BTN_UP) | In a call: (stock answers). No call: **next track** |
| Wheel Hang up | `HANG_UP` | In a call: (stock hangs up). No call: **previous track** |
| Wheel + / − | `VOL_ADD` / `VOL_DES` (BTN_DOWN then BTN_UP) | Stock handles volume; we show the volume overlay (1.5 s) |
| Wheel mute | `MUTE` | Stock mutes; overlay |
| Wheel voice | `SPEECH` | Unused. The stock launcher then flips to the original-car view; try not to fight it, just document. |
| Left spoke ◀▶▲▼ OK Back | (nothing) | Instrument cluster only; never reaches the unit |
| Knob turn | `TURN_LEFT` / `TURN_RIGHT` (BTN_DOWN, one per detent, ~80–100 ms apart when spun fast) | Previous/next rail tab (a fast spin is coalesced); inside a page: move focus (REQUIREMENTS F4, owner decision 2026-11-21) |
| Knob push | `PRESS` | Home and Media: play/pause. Other pages: enter the page, then activate focus |
| Knob slide left/right | `LEFT` / `RIGHT` | Previous/next track, **max 1 skip per 500 ms**; nothing during a call |
| Knob slide up/down | `UP` / `DOWN` | Previous/next rail tab; inside a page: one row |
| Knob Back button | `BACK` | Back |
| Knob star button | `HOME` | Home |

Media transport for third-party apps: dispatch `KEYCODE_MEDIA_NEXT`/`PREVIOUS`/`PLAY_PAUSE` through `AudioManager.dispatchMediaKeyEvent`, or use the `MediaController` transport controls of the active session.

## 5. Media

- Now playing comes from `MediaSessionManager.getActiveSessions(null)` (needs `MEDIA_CONTENT_CONTROL`, which a privileged/platform app has). Prefer the session in the playing state; covers Spotify and YT Music.
- Album-art colours: AndroidX Palette (two colours, c1 = vibrant/dominant, c2 = secondary). Clamp luminance so text never tints and contrast holds (see DESIGN).
- **Visualiser:** `android.media.audiofx.Visualizer` on session 0 (global output mix). Needs `RECORD_AUDIO` + `MODIFY_AUDIO_SETTINGS`; system app OK.
  - Capture rate ~20–30 Hz, 40 bars on Home.
  - Release it when not visible or the screen is off.
  - **Audio note:** the unit's output may go through an amp relay instead of Android's mixer path. If the Visualizer returns silence, fall back to a tempo-less animated pattern driven by playback state, and document it.
- **Spotify handoff** (user has Premium):
  - Spotify Web API, Authorization Code + PKCE (public client, no secret).
  - Redirect URI `clahome://callback`. Client ID comes from `~/.config/cla-home/spotify_client_id`, injected at BUILD time into BuildConfig through a Gradle property or local file. **Never commit it; never log it.**
  - Scopes: `user-read-playback-state user-modify-playback-state`.
  - Store tokens with Android Keystore-backed encryption (EncryptedSharedPreferences or a Keystore AES-GCM wrapper). Refresh automatically.
  - Trigger: once after boot when the network is up, and when an iPhone connects (USB attach of Apple vendor 0x05AC, or BT connect).
  - Flow:
    1. `GET /v1/me/player`. If the active device isn't this unit and `is_playing`, make sure the Spotify app on the unit is running (start its service/activity in background, or send a media button) so it appears as a Connect device.
    2. `GET /v1/me/player/devices`, pick the device matching this unit (type Automobile/Smartphone, name contains model or "Android"; make the match configurable, and remember the last matched device id).
    3. `PUT /v1/me/player` `{device_ids:[id], play:true}`.
    4. Show "Continued from iPhone" for 4 s.
  - Back off on 429; give up quietly on 401/404. Unit-test the decision logic with a fake HTTP layer.
  - The sign-in flow: an in-app screen in Apps → Settings → "Spotify account". Open the authorize URL in a browser-less way. There's no browser installed: use a WebView inside our app, then catch the `clahome://callback` redirect in the WebView itself.
- **YT Music:** no handoff API; it continues over Bluetooth from the phone if it was playing there.

## 6. Waze panel (must be fully interactive)

- Host the REAL Waze app inside the right panel of Home.
- **Primary:** `android.app.ActivityView` (hidden API in Android 9, accessed by reflection). Our app is platform-signed and privileged, so `INTERNAL_SYSTEM_WINDOW` / `ACTIVITY_EMBEDDING` / `INJECT_EVENTS` as needed. Check the AOSP 9 source behaviour: launching onto a virtual display owned by the caller, the `FLAG_ALLOW_EMBEDDED` requirement and how system callers bypass it.
- **Fallback:** a freeform-window launch with `ActivityOptions.setLaunchBounds()` and windowing mode freeform (via `settings put global enable_freeform_support 1` at deploy time), bounds = panel rect.
- **Last fallback:** a tile that opens Waze full screen.
- Make the strategy selectable at runtime and log which one worked.
- Waze keeps navigating when Home isn't visible. Our expand button opens it full screen; HOME returns.
- A next-turn chip on other pages is optional: Waze's ongoing navigation notification via NotificationListenerService, if feasible.

## 7. Behaviour rules (from design review; must hold)

- **Priority** (one overlay at a time; queue the rest):
  1. Reverse (hardware)
  2. Safety alert while moving (door/boot/bonnet open, belt, handbrake). Dark red banner until fixed.
  3. Call
  4. Warning (amber, dismissible)
  5. Feedback (climate 4 s after last change; volume 1.5 s)
  6. Everything else
- **Overlays never cover the Waze panel or dim the map.** The call card sits over the music column.
- **Moving** = speed > 5 km/h from CAN 0x35 (GPS fallback). While moving: no video, no keyboard, full-screen app UIs only when parked (Apps page shows them disabled while moving), lists capped at 6 rows.
- **Night** (low beam on): dim art to 70%, glow to 15%, whites to #E0E0E0.
- **Speed-reactive background:** always a gentle drift, faster and livelier as speed rises (formulas in DESIGN.md).
- **Performance:** the first frame of Home must be fast after boot (target < 1.5 s from activity start). 60 fps animations. Background blobs must be cheap: no RenderEffect on API 28; draw radial gradients with alpha falloff into a small offscreen buffer and scale up.
- **Pause** all animation, the Visualizer and polling when the screen is off, in standby (`com.unibroad.mcu.enterStandbyMode`) or when Home isn't visible.

## 8. Security requirements

- Our app is platform-signed and installed as a privileged app in `/system/priv-app/ClaHome/`, with a `privapp-permissions` XML. **Do NOT use `sharedUserId=android.uid.system`** unless it's truly required; prefer least privilege and document why each permission is needed.
- Export only what must be exported: the HOME activity and the `clahome://callback` handling, if done by intent filter.
  - Receivers listening to stock broadcasts are unprotected by nature, so treat their data as untrusted. Never act on them in ways that could be abused, e.g. never launch arbitrary components from extras.
- No secrets in the repo, logs or crash output. Tokens are encrypted at rest.
- Every network call uses HTTPS, with no custom trust managers.
- The WebView for Spotify sign-in has JS enabled only for accounts.spotify.com, no file access, and no `addJavascriptInterface`.
- Document known device-level risks for the owner: root adbd on Wi-Fi port 5678 with no auth, and public test keys.

## 9. Project conventions

- Kotlin, Gradle (wrapper pinned to a version compatible with the chosen AGP; JDK 17–21 available at `/Library/Java/JavaVirtualMachines/jdk-20.jdk/Contents/Home`, Homebrew JDK 27 is also present). Android SDK at `/Users/bhavish/Library/Android/sdk` (platforms android-34, build-tools 34.0.0).
- `minSdk 28`, `targetSdk 28`, `compileSdk 34`. Jetpack Compose for UI.
- Package `app.clahome`. Release APK signed with the platform key via a signing config that reads the key paths from `~/.config/cla-home/keys` (convert pk8+pem to a keystore at build time or sign post-build with `apksigner`).
- Modules or packages (single app module is fine): `ui/`, `car/` (log reader, decoders, car state, input router, stock-launcher commands), `media/` (sessions, palette, visualiser, spotify), `system/` (home, boot, waze host, permissions, lifecycle), `core/` (shared models, interfaces, DI).
- Tests: JVM unit tests for decoders (against the fixtures), the input router (debounce, call-aware mapping), the priority/overlay queue, moving/night state and the Spotify handoff decision logic. Lint must pass with no errors.
- Deployment script `deploy/install.sh` (backup first, then push to priv-app, set default home, reboot) and `deploy/rollback.sh` (restore stock launcher as home, remove our app). Write these, but **do not run them**.
