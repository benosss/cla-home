# CLA Home: master requirements checklist

This file holds every requirement the owner has decided. It is the audit baseline for the build agents and the reviewers.

**Sources:**
- the owner's conversation of 2026-11-20
- docs/ROUND3.md (round 3 build spec, owner decisions 2026-11-21/22; section M below records them)
- Claude doc "Final design (v2)": https://claude.ai/artifact/4CbqYRw7Zvb33VuV6YDjBz
- docs/SPEC.md (platform facts)
- docs/DESIGN.md (pixel spec)

If a source and this file disagree, this file wins. Each item has an ID and an owner area in brackets.

**Audit status values:**

| Status | Meaning |
| --- | --- |
| DONE | Implemented and wired end to end. Evidence: file:line and a test or screenshot. |
| PARTIAL | Exists but is incomplete or not wired. |
| MISSING | Not implemented. |
| DEVICE-STAGE | Done later on the car with the owner. Code or docs are prepared, nothing is run. |

## A. Look and layout [ui]
- **A1** Dark mode only, Style D. Tokens come from DESIGN.md: background #060608, near-black cards.
- **A2** The accent is fixed white/metallic grey everywhere: the active rail item, the progress bar and the play button. Colour is used only for status: ok #34D399, warning #F59E0B, critical #EF4444 / #3A0D0D.
- **A3** Only the music card follows the song: its tint, the visualiser, and 3 soft glows in the song's colours drifting behind the cards.
  - Text is always white or grey, never tinted.
  - Tint behind text stays dark.
  - With nothing playing the glow uses neutral grey blobs (#4A4F5A, #353943) instead of song colours (round 3, owner decision 2026-11-22, M2).
  - Glow opacity (owner pick 2026-11-22, raised from the 2026-11-21 39–47%; the same three soft blobs, only stronger): 42% parked, rising linearly with speed to 55% at 126 km/h and above (where DESIGN's min(0.6, 0.42 + v/700) curve tops out). Night is 0.75 × the day value: 31.5% parked, about 41% at most (A11).
- **A4** Motion is always a gentle drift, even when parked, and gets livelier with speed using the DESIGN.md formulas (glow, phase rate, amplitude, visualiser energy). It never freezes while driving; the owner overrode the reviewer on this.
- **A5** Right side rail, icons only with no labels, exactly 5 items top to bottom: Home, Media, Phone, Car, Apps.
  - Owner decision 2026-11-21: rail on the right, nearest the RHD driver.
  - 112 px wide. Owner decision 2026-11-22 (round 3): 96×96 buttons, radius 30, 46 px icons (were 80×80 / 34 px), 36 px padding top and bottom, spaced evenly; the active tab is the metal pill.
  - Clock at the top of the rail.
  - No camera item, because reverse is a hardware layer.
- **A6** Home layout, left to right: info column, music card, Waze panel, rail at the right edge (same widths, gaps and padding as before; DESIGN.md "Global layout").
  - Left column, top (288 tall, owner decision 2026-11-22): connection (SIM, hotspot or Wi-Fi), phone status, clock, outside temperature (from the car) and today's weather.
  - Left column, bottom (360 tall): car card. Owner decision 2026-11-22 (round 3, option C): normally a status badge ("All closed"), the climate (mode over the driver's set point) and three round toggles (Wi-Fi, mobile data, phone Bluetooth, which opens the stock phone screen); the odometer, trip time and average speed moved to the Car page. When a door, the boot or the bonnet is open, the card becomes the top-down car with the open parts swung open in amber (#F59E0B), a 2 px amber border and a warm fill, and says what is open and where ("Driver door / open / Front right"; several: "2 doors open", "Boot and 1 door open"). It turns amber for warnings too.
  - Middle: music card, 560 px wide. Owner decision 2026-11-22 (round 3, V1, M2): art beside the title, then progress, transport and an Up next / Recent / Playlists chip switcher with four covers; no source label. With nothing playing: "Nothing playing", the Spotify and YT Music buttons, Recent / Playlists chips and six covers.
  - Right of the music card: live Waze panel (728 px), then the rail.
- **A7** "Continued from iPhone" shows for a few seconds after a Spotify handoff.
- **A8** Secondary text is at least 22–26 px. Targets are at least 80 px: previous/next 88, heart 80, map button 80. Shuffle and repeat are not on Home.
- **A9** Outside temperature is shown once, from the car. Weather shows conditions, not a second temperature.
- **A10** Status tiles are flat and don't look like buttons. Trip time replaces RPM. The climate card is read-only.
- **A11** Night mode follows the car's low-beam signal: art dims to 70%, the glow to 0.75 × the day value (31.5% parked, about 41% at most; owner pick 2026-11-22), whites to #E0E0E0.
- **A12** Lockouts above 5 km/h: no video, no keyboard, full app screens only when parked, lists capped at 6 rows. Waze and CarPlay are exceptions: both are driving interfaces and can open while moving (owner decision, 2026-11-21). The stock phone screen (dialpad, contacts) stays locked while moving except during a call; calls work from the wheel and the call card (owner decision, 2026-11-21). The Home music card's chips and covers are an exception too and stay live while moving, for the passenger (owner decision 2026-11-21, M3); that card's Spotify sign-in button and its Spotify / YT Music app buttons stay locked.
- **A13** Pages follow DESIGN.md: Home, Media, Phone, Car, Apps, Settings. Every page and overlay has a Roborazzi screenshot test.
- **A14** Hidden pages and panels draw nothing. For example, the Waze card must not show on other pages.

## B. Where each Mercedes feature lives [ui + car + system]
- **B1** Car radio and the Audio 20 screen: Media source "Car radio" and a Car page "Original screen" button. Both send the stock changeMenu broadcast (`main_original` / `main_radio`). Home brings you back.
- **B2** Reverse camera: automatic in reverse (the MCU's hardware layer, untouched). This car has no accessible 360°/camera views (owner decision, 2026-11-21; the stock launcher has no camera configuration), so the Car page offers no camera buttons or knob actions.
- **B3** Doors, boot and bonnet appear on the Home car card (amber, see A6) and the Car page outline, with a red alert if one opens while moving. Right front is the DRIVER door (right-hand drive).
- **B4** Tyre pressures: TPMS reads a fixed 260 on all wheels, so treat it as unsupported and hide tyre stats. Show them automatically only if the values ever vary plausibly.
- **B5** Seatbelt, handbrake, lights, ESP and Sport go on the Car page. Seatbelt and handbrake raise alerts while moving. ESP and Sport show only if the CAN box reports them.
- **B6** Range, fuel, odometer, outside temperature, average speed and trip time appear live on the Home car card and the Car page. They come from the 0x35 running-info frame. Owner decision 2026-11-22 (round 3): the odometer, trip time and average speed show on the Car page's trip card only, no longer on the Home car card. This car's CAN box never reports fuel level (owner decision, 2026-11-21: no fuel cell). It never reports range either (0 even with the engine running), so the odometer shows in whole km with grouped digits ("70,129 km", the stock launcher's totalMileage / 10) and the Car page drops the Range cell; a nonzero range, if one ever arrives, shows again (owner decision, 2026-11-21). Average speed shows a value or a one-word reason ("Parked", "Starting", "No signal"), never a bare "—".
- **B7** Climate status shows on Home and the Car page. The climate overlay appears when the climate panel is used and hides 4 s after the last change. The CAN box sends the climate frame only on a change, so the last state the car reported is kept with its time in device-protected storage and shown after an app restart or reboot; "—" only if the car never reported one.
- **B8** Car volume: an overlay bar on the driver's side (right edge) while the volume changes, hiding after 1.5 s. Since the rail moved right it slides in over the rail, so it no longer touches the map. The owner-approved G3 exception (2026-11-21: it may overlap the right edge of the Waze map but never dims it) still stands if it is ever needed.
- **B9** Bluetooth calls and contacts live on the Phone page (stock BT via `main_phone`). The incoming-call overlay can appear on any page.
  - **Our call bar** (owner request 2026-11-24: "our own UI for the phone call"; owner chose covering over patching the stock launcher). The stock BT service shows its own call window (`FloatSystemCallDialog`, 1050 × 150 px, top centre) for every call unless its own phone screen is in front, and no app can hide it. Our bar (`ui/overlay/CallBar.kt`, `CallBarWindow.kt`) is drawn in a higher window layer over that exact place plus a 12 px margin, on every screen, so the stock window never shows. While it is up it is the only call UI: Home draws no call card or banner, but the knob still answers and hangs up through Home's call logic, with the ring shown on the bar. It is hidden in reverse, in standby and while the stock launcher is in front (its phone screen has its own controls). Like the stock window, it covers the top left of the Waze map during a call (a G3 exception the stock window already forced).
- **B10** Bluetooth music is a Media source, showing track and artist from the phone.
- **B11** Waze full screen: the expand button on the panel. Home puts it back in the panel.
- **B12** CarPlay (ZLink) lives in Apps and opens only when tapped. It can open while moving, like Waze (owner decision, 2026-11-21). ZLink stays hidden: the tap unhides and opens it, and it is hidden again at standby even with a session connected, and at boot, wake or when a session ends unless the tile was tapped in this drive. A phone that stays linked never brings CarPlay back by itself; every drive starts on our Home (owner decisions, 2026-11-21 and 2026-11-25).
- **B13** Sound (bass, treble, balance, fader): Apps → Settings → Sound opens the stock sound settings. The "tuned EQ" is DEVICE-STAGE.
- **B14** Screen off and brightness live in Apps → Settings. Long-pressing Home on the rail turns the screen off with the stock `main_close_screen` command.
- **B15** Stock system settings: Apps → Settings → "Mercedes system" (`main_setting`).
- **B16** Parking sensors: inside the reverse-camera view (stock) and on the Car page (radar frames 0x04/0x05).
- **B17** The Apps page lists the launchable apps (Waze, Spotify, YT Music, Google Maps, etc.). Disabled bloatware is excluded. Full app screens open only when parked.
  - Owner decision, 2026-11-21 (a clean UI): Waze, Spotify, YT Music, CarPlay, Google Maps, Mercedes (the car's original screen, `main_original`), Play Store, the owner's own apps, then Settings. Stock-ROM apps never show (an allow-list for system apps, not a deny-list; rule in `ui/AppCatalog.kt`); UI only, nothing is disabled on the unit.
  - Owner decision, 2026-11-21: the "Radio" tile is renamed "Mercedes". It opens the original Mercedes screen (`main_original`, the same screen as the Car page's "Original screen" button, which stays) and opens while moving (B1). Its icon is a plain line car front (Lucide style), never the Mercedes logo.
- **B18** WhatsApp: not for now. The voice key is unused but must not break stock behaviour.

## C. Waze [system + ui]
- **C1** The right panel runs the real Waze app embedded: ActivityView via reflection, using the privileged app's rights. It is fully interactive: pinch-zoom, pan, search, reports and rerouting.
- **C2** Fallbacks: first a freeform window pinned to the same bounds, then full screen. Log the chosen strategy.
- **C3** Waze keeps navigating on every page. A next-turn chip shows on other pages, taken from the Waze notification via the NotificationListener.
- **C4** Turn prompts mix over the music using the stock "navigation mixing" setting. Leave that setting on.
- **C5** Option B: the same Waze account on phone and car. This is owner setup only; document it.
- **C6** Option C, "Send to CLA", relayed through ntfy.sh (the owner's choice):
  - **iPhone side:** a Shortcut in the Share sheet POSTs the shared Waze link or location to `https://ntfy.sh/<secret topic>`.
  - **Car connection:** one streaming subscription (`/json` stream) over the SIM's data. It reconnects with exponential backoff, pauses on screen-off and MCU standby, and fetches the last 30 minutes on reconnect.
  - **Validation:**
    - accept only Waze links (`waze.com/ul…`, `ul.waze.com…`), `ll=lat,lon` coordinates or a plain address/query;
    - maximum 2 KB;
    - ignore messages older than 30 minutes;
    - dedupe by message id;
    - never open arbitrary URLs.
  - **Action:** start navigation with a `waze://?ll=…&navigate=yes` or `waze://?q=…&navigate=yes` intent so it shows in the embedded panel. Show a short "Route from iPhone" feedback toast or banner.
  - **Secret:** the topic must NOT be in the APK (owner decision, 2026-11-21). `deploy/install.sh` (and `deploy/provision-ntfy.sh` for re-provisioning) provisions it from `~/.config/cla-home/ntfy_topic` (24–64 chars of `[A-Za-z0-9_-]`; the owner's is 32) into the app's private device-protected storage, owned by the app's uid with mode 600. It never goes on a command line, and is never echoed, logged, committed or shown in screenshots. The app reads it at runtime. If it's missing or invalid, the relay is DISABLED and Settings says how to set it up.
  - **Owner setup:** Settings shows a QR code of the publish URL. docs/SEND-TO-CAR.md describes the iPhone Shortcut setup without the secret.
- **C7** Dark map (owner request 2026-11-23, on trial: Waze's night map is navy, not black, and reads grey on the unit). The panel's frames go through a GPU filter (`system/waze/WazeDarkFilter.kt`) that finds the map background (the frame's most common colour) and pulls it, and other dim fills, towards black. The route, roads, labels, alerts and saturated colours (traffic red) are unchanged, and a light day map passes through untouched. Waze and its touch input are unchanged. This is an owner-approved exception to G3 ("nothing dims the map"), for the background only. Strength: `adb shell setprop debug.clahome.wazedark off|medium|strong` (default medium), read each time the panel's surface appears. The panel only: Waze full screen isn't filtered. If the filter fails, the panel shows the unfiltered map.

## D. Media [media + ui]
- **D1** Media sessions come from `MediaSessionManager.getActiveSessions` (Spotify, YT Music, BT music, others). The app picks the active session and controls it.
- **D2** The album-art palette drives the music card tint and the glow colours, clamped for contrast.
- **D3** The visualiser runs on audio session 0. If capture is silent (audio may go through the amp relay), fall back to an animated pattern driven by playback state. Energy scales with speed.
- **D4** Spotify continues from the iPhone automatically:
  - **When:** on car start, screen wake or plug-in, check the Spotify account. If the iPhone is playing, transfer playback to the car's Spotify at the same song and position via Connect (`PUT /v1/me/player`), and the phone goes quiet. This works without the cable.
  - **Sign-in:** PKCE with redirect `clahome://callback`, a one-time WebView sign-in on the screen, EncryptedSharedPreferences and token refresh. Token storage may be the Android Keystore AES-256-GCM wrapper (equivalent to EncryptedSharedPreferences, which is deprecated). The owner was told on 2026-11-21 and the wrapper stays.
  - **Several accounts, picked by the phone** (owner request 2026-11-24: "auto switch Spotify account based on the Bluetooth device connected; sync media/music based on the account"). CLA Home keeps one sign-in per Spotify account (Settings → Spotify account → Add account), each with its own encrypted tokens (`media/spotify/SpotifyAccountManager.kt`, rules in `SpotifyAccounts.kt`). The phone connected to the stock Bluetooth module picks the account: the one it is linked to, else the first account (the default, e.g. for a friend's phone); no phone connected changes nothing. The first account is linked to the phone connected when it signs in; a later one is linked on the Spotify page ("Use for <phone>", parked) while that person's phone is connected, so the owner adding someone else's account never moves his own phone. When the account changes, the handoff, the music card's Recent / Playlists, the Media page and the Connect device picker all switch to it (lists refetched at once, the old account's cache dropped); the car's Connect device id is remembered per account. The single sign-in from before becomes the first account on its own (`GET /me`, online). Still to do: switching the car's own Spotify app between its signed-in accounts (no public intent; needs the car).
- **D5** YT Music can't be transferred; it shows through its media session (BT audio from the phone, or the app on the unit).
- **D6** Media page: sources (Spotify, YT Music, Car radio, Bluetooth audio), now playing with the visualiser, and up next.
- **D7** The Spotify client ID is read from `~/.config/cla-home/spotify_client_id` and never printed or logged.

## E. Car data [car]
- **E1** Read logcat (READ_LOGS) for the `driverlog_canbox` raw frames and the `listenlogread` callbacks. No patch to the stock launcher.
- **E2** Decode these frames: 0x01 base, 0x02 keys, 0x03 climate, 0x04/0x05 radar, 0x08 time, 0x12 original view, 0x35 running info (speed, fuel, range, odometer, outside temperature, RPM) and 0x7f version. Log 0x36/0x37 as unknown.
- **E3** Fixture tests check this ground truth: 29.0 °C outside, 0 km/h, gear P, fuel about ½, handbrake on, low beam on, and the door timeline from SPEC §3.
- **E4** Bluetooth call state comes from the stock BT protocol log (`tag-bt2`) and/or the callbacks, mapped into CallState.
- **E5** The data bridge can be plugged in as a second CarDataSource. It is a fallback only and is not built now.
- **E6** Health tracking: last frame time, frames per second and source. The UI shows stale data as stale.

## F. Steering wheel and knob [car + ui]
- **F1** Wheel Answer / Hang up: during a call, stock behaviour (answer / hang up). With no call, Answer = next song and Hang up = previous song.
- **F2** Volume +/− and mute keep stock behaviour, plus the on-screen volume bar.
- **F3** The left spoke never reaches the unit, so the dashboard keeps working. Never block or consume stock key handling.
- **F4** Knob (our UI in front; with reverse or the original screen up every knob key is ignored, the wheel track keys still work):
  - Owner decision, 2026-11-21 (the old mapping "felt weird"): the knob walks the rail tabs, slides skip songs, and a push enters a page. It replaces the earlier mapping (turn = song skip on Home, slide left/right = rail page).

    | Knob | Tab level (no focus ring) | Inside a page (focus ring showing) |
    | --- | --- | --- |
    | Turn clockwise / anticlockwise | Next tab down / previous tab up the rail (Home, Media, Phone, Car, Apps), one per detent, switching at once, no wrap-around. A fast spin is coalesced: the pages in between aren't shown, it lands on start + detents (clamped) | Next / previous item |
    | Slide down / up | Next / previous tab, like turning | One row down / up (the Apps grid: a row of 4; lists: one item) |
    | Slide right / left | Next / previous song on every page, at most 1 skip per 500 ms; nothing during a call | Same |
    | Push | Home and Media: play/pause. Phone, Car, Apps, Settings: enter the page (the ring appears on the first item) | Open the focused item (A12 lockouts apply while moving) |
    | Back | Dismiss a dismissible alert, else back up a page | Leave the page level (the ring goes; turning switches tabs again) |
    | Star | Home | Home |

  - A touch, any navigation or 8 s without the knob also leaves the page level.
  - Overlays with buttons keep taking the knob (turn and slide up/down move their buttons, push presses): the ringing/dialing call card on every page, and warnings except on Home and Media, where a warning leaves the knob to the tabs and the music and knob Back dismisses it. A ringing or dialing call on the Phone page puts the knob in the page with the ring on Answer / Hang up, like the call card it replaces.
  - Wheel Answer / Hang up stay next / previous song with no call (F1).
- **F5** Tell turn from slide using the log, because the stock launcher injects both as DPAD 21/22. Don't handle an action twice (the injected DPAD key and the log event).
- **F6** The SPEECH key is unused and must not break stock behaviour.

## G. Overlays and priority [car + ui]
- **G1** Priority order, highest first:
  1. Reverse (hardware).
  2. Safety while moving: door, boot or bonnet open, seatbelt off, or handbrake on. Dark red banner with a red edge and icon; stays until fixed.
  3. Calls: the incoming-call card covers the music column, with Answer on the driver's side and 110 px buttons. The wheel buttons work even in reverse.
  4. Warnings: low tyre, or lights on when parked. Amber, dismissable; the car card stays amber afterwards.
  5. Feedback: the climate card (4 s) and the volume bar (1.5 s).
  6. Everything else.
- **G2** One overlay shows at a time. The others queue and come back in order.
- **G3** Nothing except reverse covers the Waze panel or dims the map; the only exceptions are the slim volume bar (B8) and the panel's own two buttons, expand and search (owner request 2026-11-21: search opens Waze full screen, where its "Where to?" has room). Alerts (safety, warnings, "Route from iPhone") and the climate card are one compact pill at the top, centred in the part of the screen without the map: on Home between the left screen padding and the Waze panel, on the other pages across the whole screen, above the Home clock's digits (owner decision, 2026-11-21: "centered on the screen but not in the way of anything important"). The call card (and the active-call banner) is centred in the same map-free part of Home; the volume bar sits over the rail at the right edge.
- **G4** After reverse, you're back on the exact page you were on. Music ducks (stock behaviour).

## H. System and deploy [system]
- **H1** Always boot into our homescreen as the default HOME. The stock `com.touchus.benchilauncher` stays installed and its MainService keeps running; start it and keep it alive explicitly.
- **H2** CarCoreService hosts the long-running sources, follows screen on/off and the MCU `wakeUp` / `enterStandbyMode` broadcasts, and runs work on background threads.
- **H3** Driving state uses CAN speed with hysteresis around the 5 km/h lockout threshold. Night state comes from low beam.
- **H4** Connectivity:
  - SIM by default, home Wi-Fi when in range.
  - The iPhone hotspot is saved as a fallback: when it's on, the screen joins it and stops using SIM data.
  - The Home status line shows SIM, hotspot or Wi-Fi.
- **H5** Weather from Open-Meteo for the last known location: 30-minute cache, HTTPS, works offline.
- **H6** Deploy scripts (agents never run them):
  - `deploy/install.sh`:
    1. Back up first.
    2. Push the priv-app and the privapp-permissions XML.
    3. Set HOME.
    4. Keep ZLink hidden (`--unhide-zlink` to opt out; B12).
    5. Keep the stock services.
  - `deploy/rollback.sh`:
    1. Restore the stock HOME.
    2. Remove our files.
    3. Restore the settings (`screen_off_timeout=60000`, `stay_on_while_plugged_in=0`).
    4. Reboot.
- **H7** `deploy/bootanim-off.sh` and `deploy/bootanim-restore.sh`: back up the boot animation, then disable it. Prepared but NOT run; this is done LAST with the owner.
- **H8** The release APK is platform-signed, and the build verifies signer SHA-1 27196e386b875e76adf700e7ea84e4c6eee33dfa. Privileged permissions come from the privapp XML. No sharedUserId.
- **H9** A SIM data-usage warning, shown in Settings: the data used this month, read from NetworkStatsManager.
- **H10** After a standby/wake cycle CLA Home is in front again without a key press (seen on the car 2026-11-22: at ACC off the stock launcher force-stops us and leaves its own Launcher in front). About 2 s after the wake (the stock `<<<onWakeUp` line or `wakeUp` broadcast, or our process start finding the car awake), if the stock launcher is in front, HomeActivity comes to the front once, keeping its page. Never against the owner: not if they opened a stock screen through us in the last 30 s, not during a call or reverse, at most once per wake, and never by disabling or patching the stock launcher (`system/WakeRecovery.kt`).

## I. Security [all]
- **I1** No secrets in git, logs or screenshots: the Spotify client ID, the ntfy topic, tokens and the platform key.
- **I2** Components and inputs:
  - Exported components are kept to a minimum.
  - Receivers validate the action, the extras and the sender.
  - The share relay validates its payload.
  - No arbitrary URL is ever opened.
  - The WebView is locked down: no JS bridges, only Spotify account domains, no file access.
- **I3** HTTPS only, with cleartext disabled.
- **I4** No PII (locations, names, phone numbers) in release logs.
- **I5** Device hardening notes go in the docs (root adb on Wi-Fi port 5678, public test keys). This is a DEVICE-STAGE decision with the owner.

## J. Performance [all]
- **J1** Fast cold start to the first frame. Lazy init; nothing heavy in `onCreate`.
- **J2** The glow and visualiser animate without recomposing the tree every frame, and hold the display's full rate on the MT6771 (the panel runs at 47.35 Hz: a 21.1 ms frame budget, docs/PERFORMANCE.md).
- **J3** The logcat reader is efficient: filtered by tag, low CPU, bounded buffers.
- **J4** Bitmap sizes are bounded, the APK size is checked, and there are R8 keep rules for reflection.

## K. Device stage (with the owner, not in this build)
- **K1** Sound tuning.
- **K2** Wireless CarPlay setup.
- **K3** Boot animation removal (last).
- **K4** Restore the keep-awake settings.
- **K5** Spotify sign-in on the unit.
- **K6** Same Waze account on both devices.
- **K7** iPhone Shortcut setup.
- **K8** Device hardening.

## L. Motion [ui] (owner direction 2026-11-21: iOS-style, smooth and fluid; details in docs/MOTION.md)
- **L1** Every UI movement is a spring from the token set in docs/MOTION.md. It is interruptible and keeps its velocity when retargeted. No fixed-duration tweens for movement; colour crossfades and the A4 glow drift are the only time-based animations.
- **L2** Press feedback on finger-down within one frame, built into the shared tap modifier. Actions never wait for an animation.
- **L3** Spatial continuity: the rail pill slides between items; pages shift along the rail direction; banners drop from the top; the volume bar slides in from the right edge; the call card morphs into the call banner; the artwork flies from the music card into Media; app launches zoom from their tile.
- **L4** While moving: no overshoot, crossfades instead of travel for pages and tracks, halved overlay travel, no staggers. Safety alerts and warnings are legible within 150 ms, moving or parked. Values that update faster than once a second never animate.
- **L5** Lists and grids: 1:1 drag, iOS deceleration and rubber-band edges.
- **L6** The Waze panel never animates (G3, and it is a separate surface).
- **L7** Smooth: transform and alpha only, draw-phase reads, bounded recomposition during transitions, the display's full 47.35 Hz (21.1 ms per frame) on the MT6771, and AOT compile at install.
- **L8** Respects the system animator duration scale (0 = alpha-only crossfades).
- **L9** Verified with recordings of the real app (GIF plus filmstrip per moment, parked and moving) for the owner's sign-off, and with goldens that are unchanged at rest.

## M. Round 3: the final Home (owner decisions 2026-11-21/22; build spec docs/ROUND3.md)
- **M1** Car card option C (owner decision 2026-11-22): see A6. Normal face: "All closed" badge, climate mode over the driver's set point, Wi-Fi / Data / Bluetooth round toggles. Anything open: the top-down car with the open parts swung open in amber, a 2 px amber border and a warm fill, "<Part> / open / <place>" (RHD: the driver's door is front right). The two faces swap in place with the MOTION.md swap, never a blink. The odometer, trip time and average speed moved to the Car page (B6).
- **M2** Music card V1 (owner decision 2026-11-22): 560 × 672, padding 28; 160 px art beside a 38 px title and 26 px artist, the 22-bar visualiser, progress, transport (92 px play, gap 56); a chip switcher with four 116 px covers (titles wrap at word boundaries, at most 2 lines). No source label: "Continued from iPhone" takes the visualiser's place. Nothing playing: "Nothing playing" / "Tap a cover to play", Spotify and YT Music buttons, Recent (default) and Playlists chips, six 136 px covers in a 3 × 2 grid, neutral grey glow (A3).
  - Chips and their data (owner decision 2026-11-21): **Up next** = the playing app's media-session queue (a tap skips to the item); **Recent** = Spotify recently played (`GET /v1/me/player/recently-played`, one entry per track, newest first); **Playlists** = the owner's playlists (`GET /v1/me/playlists`, Spotify's image, "N songs"). Not "Top songs".
  - A Recent or Playlists tap plays on the car at once (Spotify Premium): `PUT /v1/me/player/play` on the unit's Spotify device (uris for a track, context_uri for a playlist); if the Web API can't do it, the uri goes to the unit's Spotify media session (`playFromUri`, no UI). Only when that fails too, and only when parked, a `spotify:` deep link into the unit's Spotify app (it opens full screen over the Waze panel, so never while moving, A12/G3; round 3 safety review 2026-11-22). The Web API part has one 8 s deadline from the tap; past it, or when the play request may already have reached Spotify, nothing else is tried and no screen opens.
  - The extra scopes need one fresh Spotify sign-in; until then (or signed out) a list shows "Sign in to Spotify to see this" with a button to the sign-in flow, never an error. Lists are cached (shown at once, refreshed in the background on chip open, Home in view and track change, at most once a minute per list); offline shows the cached copy quietly. Covers load off the main thread, downscaled to the drawn size, with a memory and a 16 MB disk cache (docs/SECURITY.md).
- **M3** No lock while moving for the music card's chips and covers (owner decision 2026-11-21): the passenger may switch chips and tap covers while the car moves. This overrides A12 for those two controls only; the card's sign-in button (it opens a keyboard) and its Spotify / YT Music app buttons (full app screens) stay locked.
- **M4** Background glow, soft blobs (owner pick 2026-11-22): today's three blobs, paths and drift unchanged; strength 0.42 parked, linear to 0.55 at 126 km/h and above, night 0.75 × (0.315 to about 0.41). See A3, A11.
- **M5** Icon rail 96 × 96 buttons, radius 30, 46 px icons (owner decision 2026-11-22): see A5. Clock/weather card 400 × 288 (A6).
- **M6** Standby recovery (seen on the car 2026-11-22): see H10.
