# CLA Home: on-car test plan

Staged tests on the real car.
Made to be read on a phone in the car.
Tick the boxes as you go.

Every command runs on the Mac, from the repo root.
Every session ends with `deploy/collect.sh`.
The orchestrator reads `deploy/captures/<time>-<label>/`.

**Safety first.**
The driver never touches the screen while the car moves.
In session 2 a passenger does every screen step.

## The kit

| Script | What it does | Changes the unit? |
| --- | --- | --- |
| `deploy/preflight.sh` | One OK/WARN/FAIL line per check. Exit 0 = ready. | Never |
| `deploy/install.sh` | First install, or when /system files change. Reboots. | Yes (backed up) |
| `deploy/provision-ntfy.sh` | Send-to-CLA topic. `install.sh` runs it for you. | Yes |
| `deploy/update.sh` | A new build in ~1 min. No reboot. | Yes (backed up) |
| `deploy/update.sh --revert` | Puts the previous build back. | Yes |
| `deploy/collect.sh` | Evidence into `deploy/captures/`. | Never (`--reset-gfx` only resets frame stats) |
| `deploy/rollback.sh` | Stock launcher back, CLA Home removed. Reboots. | Yes (backed up) |

Every changing script has `--dry-run`.
Captures stay on the Mac. Never commit or share them:
- logcat may hold phonebook lines (names, numbers) from the stock BT module;
- a screenshot may show a caller or the Send-to-CLA setup QR (a secret).

The service dump (`dump.txt`, from `dumpsys activity service app.clahome/.system.CarCoreService`) holds states and rates only.
No names, numbers, places, track titles, topic or URL.

## Before you go (every session)

- [ ] Car parked, handbrake on.
- [ ] Ignition on. Engine running if you check range or RPM.
- [ ] Mac on the same Wi-Fi as the unit (home Wi-Fi).
- [ ] Build the release on the Mac (first session, or after code changes):
  ```sh
  scripts/gradle-locked.sh assembleRelease --console=plain
  ```
- [ ] Point the scripts at the unit:
  ```sh
  export ANDROID_SERIAL=192.168.100.15:5678
  ```
- [ ] Run the preflight:
  ```sh
  deploy/preflight.sh
  ```
- [ ] It ends with `READY`. Read every WARN.
- [ ] Before the first install: a non-Wi-Fi way in (USB adb or UART). `install.sh` asks.

## Session 1: parked (30–40 min)

Goal: install, first boot, everything works while parked.

### 1.1 Install (about 10 min)

- [ ] See every change first:
  ```sh
  deploy/install.sh --dry-run
  ```
- [ ] Check the dry run says:
  - "Every privileged permission the APK requests is whitelisted" (parses the unit's permission levels);
  - no "lacks activities_on_secondary_displays" warning. If it warns, add `--multidisplay` below.
- [ ] Install:
  ```sh
  deploy/install.sh
  ```
- [ ] Type `recovery-ok`, then `y`.
- [ ] Wait for the reboot (up to 3 min). It provisions the Send-to-CLA topic itself (step 6).
- [ ] The last lines say "Send to CLA topic: provisioned".
  If it says FAILED: `deploy/provision-ntfy.sh`.
- [ ] Check again:
  ```sh
  deploy/preflight.sh
  ```
  "CLA Home system (<code>)" and HOME `app.clahome/.HomeActivity`.
- [ ] Baseline capture (and start the frame stats from zero):
  ```sh
  deploy/collect.sh --label s1-first-boot --reset-gfx
  ```

### 1.2 First boot (3 min)

- [ ] Our Home shows after the reboot, not the stock launcher.
- [ ] Note how long the stock launcher flashed first (seconds).
- [ ] Apps → Settings → About and diagnostics:
  - [ ] "Car data": `logcat ok` with a frame rate.
  - [ ] No "uid unchecked" in the car data line.
  - [ ] "CAN box" shows a version.
  - [ ] The Waze strategy (embedded = ActivityView).
  - [ ] Stock service line: no problem.
- [ ] No "CLA Home keeps stopping" dialog.

### 1.3 Smoke checklist (15–20 min)

**Home and rail**
- [ ] Home renders: time card, car card, music card, Waze panel.
- [ ] Rail: Home, Media, Phone, Car, Apps each open. The pill slides.
- [ ] Back on Home the Waze panel is back, same place.
- [ ] Other pages show no Waze panel.

**Waze panel**
- [ ] Waze runs inside the panel (not full screen).
- [ ] Tap, pan and pinch-zoom work in the panel.
- [ ] Search box and keyboard work (parked).
- [ ] Expand button → Waze full screen.
- [ ] Home → Waze goes back into the panel, no restart (map keeps its place).
- [ ] Ignition off, wait, on with Waze in the panel (the stock launcher force-stops Waze, so it cold-starts): Waze ends up back in the panel by itself, without pressing HOME, within about 15 s of our Home showing. Waze may show full screen for a moment while it starts; our Home comes back over it, then Waze moves into the panel (`logcat.txt`: `Waze is still starting; bringing it into the panel in … s`, then `Waze is back in the panel`; no `BadTokenException` crash from Waze). Fixed 2026-11-23: Waze stayed full screen for 90 s until HOME was pressed.
- [ ] Sign Waze into the same account as the iPhone (owner setup, K6).

**Music card**
- [ ] Bluetooth audio from the iPhone: track and artist show.
- [ ] Previous / play-pause / next work.
- [ ] Spotify on the unit (if installed): the card follows it.
- [ ] Music playing, ignition off, wait, on: CLA Home in front (not Spotify / another app full screen) and the music resumes within about 10 s (`logcat.txt`: `WakeRecovery: Back in front over the stock media restore` or `Restore check: HOME_IN_FRONT`).
- [ ] Visualiser moves. Diagnostics says `real` or `synthetic`.
- [ ] Car on AUX or Radio, Spotify playing on the unit: no "Switch it to AUX" hint on the card (removed 2026-11-23).
- [ ] Tap the artwork when parked: Spotify / YT Music opens at the current song. While moving: "Opens when you're parked" on the art, nothing opens.
- [ ] Media → Up next (Spotify, then YT Music): the songs after the current one show; tap one and it plays. (`logcat.txt`: `Up next: N shown of M queued, current item at X` and `Up next tap: sent`.)

**Media page v4** (Spotify signed in; mock-ups in `docs/mocks/media-v4/`)
- [ ] Media page: slim source bar on the left (icons only), the playing source on a lighter tile in its colour with a dot. No "● Spotify" label next to the title.
- [ ] Home music card, Up next and Recent covers: a tap still plays at once and stays on Home.
- [ ] Home music card, Playlists chip, tap a cover: the Media page opens with that playlist (header, songs in two columns: 1-5 left, 6-10 right). Nothing starts playing. If the playing song is in it, its row is green with the equaliser and on screen.
- [ ] Tap a song row: it plays in that playlist (the next songs are the playlist's, `logcat.txt`: `Play in context on car: web_api`). Play pill = from the first song; shuffle button = shuffle on.
- [ ] A long playlist (100+ songs): scroll to the end; the songs keep coming (paged), fling and rubber band feel like the other lists.
- [ ] "‹ Now playing", the Music rail tab and the knob's Back each return to Now playing. While a playlist plays, "From <playlist>" shows under the album; a tap reopens it.
- [ ] Library (bottom of the source bar): the side card switches to Playlists; a row opens the playlist.
- [ ] Knob with a playlist open: turn = the ring walks the songs by number (starts on the playing song), push = plays it, Back = Now playing with the ring on that playlist's row; Back again = tab level (turn switches tabs, push = play/pause).
- [ ] Sign out (Settings → Spotify account) and open a playlist: "Sign in to Spotify to see this" and the Sign in button, no crash. Offline (hotspot off): one line, no crash; it loads when the connection is back.
- [ ] YT Music playing: Now playing and Up next work as before; playlists still open (they are Spotify's).
- [ ] Moving (passenger): the songs still scroll and play by touch, nothing opens Spotify full screen, the playlist opens with a plain crossfade.

**Car card and Car page** (engine running)
- [ ] Outside temperature matches the cluster.
- [ ] Range shows (engine on), average speed in the fuel slot.
- [ ] Open the passenger door: car card turns amber/red, Car page outline shows it. Close it.
- [ ] Car page: lights, handbrake, seatbelt rows look right.
- [ ] Press ESP OFF (parked), then back on. Note if the Car page shows it.
- [ ] Parking sensors (if you can switch them on): walk to each corner. The arc on the matching side reacts. Note the distance scale.

**Steering wheel and dashboard**
- [ ] Volume +/− and mute still work. The dashboard still works.
- [ ] No call: Answer = next song, Hang up = previous song.
- [ ] The volume bar shows on the right edge for 1.5 s.
- [ ] The bar's level follows the car volume (note if it doesn't).

**Console knob**
- [ ] Turn clockwise = next tab down the rail (Home, Media, Phone, Car, Apps), anticlockwise = back up; stops at both ends.
- [ ] A fast spin lands on the right tab without flashing the pages in between.
- [ ] Slide up/down = previous/next tab too.
- [ ] Slide right/left = next/previous song on every page (not during a call).
- [ ] Push on Home and Media = play/pause (Media with a playlist open: the push plays the focused song instead).
- [ ] Push on Phone, Car, Apps or Settings = the focus ring appears; turn moves it, push opens, Back hides it (turn switches tabs again).
- [ ] Star = Home.

**Climate**
- [ ] Change temperature or fan on the climate panel.
- [ ] The climate card shows and hides 4 s after the last change.

**Reverse camera**
- [ ] Engine on, foot on the brake, select R: the stock camera shows.
- [ ] Back to P: you return to the page you were on.

**Calls** (iPhone paired with the stock BT)
- [ ] Incoming call: our call card shows, Answer on the driver's side.
- [ ] Answer from the wheel. Hang up from the wheel.
- [ ] Outgoing call from the iPhone: the call banner shows.
- [ ] Note: does the stock call window ALSO show over our Home (duplicate)?
- [ ] Phone page → Open phone: the stock phone screen comes to the front.
- [ ] Phone connected, then a deploy (or ACC off/on cycle): Quick controls → Phone Bluetooth shows the phone
      (not "No phone connected") without reconnecting it; play BT music if it doesn't. Turn the iPhone's
      Bluetooth off: it says "No phone connected" within a few seconds and stays so after another deploy.

**Stock screens**
- [ ] Settings → Mercedes system settings: the stock settings come to the front.
- [ ] Media → Car radio / Bluetooth: the stock screen comes to the front.
- [ ] Home brings you back each time.

**Floating ball and screen off**
- [ ] Note the stock floating ball's size and position.
- [ ] Drag it once to the bottom-left corner (owner setup). It stays there.
- [ ] Settings → Screen off. Touch the screen: it wakes.
- [ ] Long-press Home on the rail: screen off. Touch: it wakes.

**Settings, Send to CLA**
- [ ] Settings → Send to CLA says Connecting, then Listening.
- [ ] Show setup code (parked). Scan the QR with the iPhone camera at arm's length.
- [ ] Build the iPhone Shortcut from the QR (docs/SEND-TO-CAR.md sections 2–3, K7).
- [ ] Hide the setup code. Never screenshot it.
- [ ] Brightness: change it in the stock settings. Note if the screen follows.

### 1.4 Collect (2 min)

- [ ] Leave Settings (the setup code must be hidden).
- [ ] Capture:
  ```sh
  deploy/collect.sh --label s1-parked
  ```
- [ ] Optional screen image, only if nothing private shows:
  ```sh
  deploy/collect.sh --label s1-screen --screenshot
  ```
  It warns first and refuses unless the dump says `setupCode: hidden`.

## Session 2: a short drive (20–30 min)

**The driver never operates the screen while moving.**
**A passenger does every screen and Mac step.**
Pull over safely if anything needs the driver.

### 2.1 Before moving (parked)

- [ ] `deploy/preflight.sh` says READY.
- [ ] Start the frame stats from zero:
  ```sh
  deploy/collect.sh --label s2-start --reset-gfx
  ```
- [ ] Send to CLA: on the iPhone, share a nearby place → "Send to CLA".
- [ ] Waze in the panel starts the route. "Route from iPhone" shows.
- [ ] Open a full-screen app while parked (e.g. YT Music from Apps). Leave it open.
- [ ] Best evidence: Mac and unit both on the iPhone hotspot, so the passenger can capture on the way
  (`ANDROID_SERIAL=<unit's hotspot IP>:5678`; the IP is in the unit's Wi-Fi settings).
  Otherwise drive a loop that ends back in home Wi-Fi range.

### 2.2 Moving (passenger checks)

- [ ] The full-screen app gives way to our Home once moving.
- [ ] Lockouts on: Apps tiles locked (Waze and CarPlay stay open), no keyboard, lists cut to 6 rows, Settings rows locked.
- [ ] Phone page: dialpad/contacts locked (calls still work from the wheel).
- [ ] The glow gets livelier with speed and never freezes.
- [ ] Next-turn chip: switch to Media; the chip shows Waze's next turn.
- [ ] Tap the chip: back to the map.
- [ ] The chip's text matches Waze (turn arrow, distance, street).
- [ ] Waze voice prompts mix over the music.
- [ ] Waze full screen, then change volume on the wheel: the volume bar shows over Waze.
- [ ] Safety alert, only if it can be done safely: at walking pace in an empty car park, the passenger unbuckles their own belt for 2 s. A red banner shows (also over full-screen Waze). Never open a door, release the handbrake or the driver's belt to test this. Skip if it doesn't trigger.
- [ ] Settings → diagnostics (passenger): speed source CAN or GPS.
- [ ] Send to CLA on the move: the passenger shares a second place. The route changes (at most one per 30 s).

### 2.3 After the drive (parked, within 1 min of stopping)

- [ ] Capture (the dump's frame rates cover the last 60 s):
  ```sh
  deploy/collect.sh --label s2-drive --minutes 45
  ```
- [ ] Note anything odd: wrong lockout, missing alert, stutter.

## Session 3: accounts, CarPlay, performance, ignition (40–60 min)

### 3.1 Spotify (K5)

- [ ] Play Store on the unit: update Android System WebView first (the sign-in refuses Chromium < 80). The car's ROM ships an AOSP WebView (66) that Play Store can't update: there, Google Chrome (80 or newer) must be installed instead.
- [ ] Settings → Spotify account → sign in (parked).
- [ ] Sign in via Chrome (old WebView, 2026-11-23): tapping "Sign in" opens Spotify's login in Chrome straight away (if not, tap "Sign in with Chrome"). Sign in and agree. The unit comes back to CLA Home by itself, shows "Signing in…", then the Spotify account page says signed in; Chrome is no longer in front. `logcat -s SpotifyAuth` shows only `Browser sign-in redirect: code`, never a URL or code.
- [ ] Cancel once in Chrome (Spotify's "Cancel" on the consent page, if shown): CLA Home says "Sign-in was cancelled".
- [ ] Without Chrome (or with it turned off) the screen says to install (or turn on) Google Chrome and "Open Play Store" opens Chrome's page.
- [ ] Play Spotify on the iPhone, then switch the car off and on (or screen off/on): playback moves to the car.
- [ ] "Continued from iPhone" shows for a few seconds.
- [ ] Note the unit's name in Spotify Connect. If it isn't found, pin it in the picker.

### 3.2 CarPlay (ZLink, K2)

- [ ] After the install (and after every ignition cycle) ZLink is hidden: connect the iPhone without tapping anything; CarPlay must NOT open by itself.
- [ ] Apps → CarPlay: the tile says "Starting CarPlay…" for a moment, then ZLink opens (wired first, then wireless). `logcat -s CarPlay`: `ZLink unhidden for CarPlay`, `CarPlay opened`.
- [ ] Switch the ignition off with no phone connected: `ZLink hidden again (standby)` in the log; after the next start CarPlay doesn't open by itself.
- [ ] With CarPlay connected, switch off and on again: CarPlay stays usable (not hidden while CONNECTED).
- [ ] Change volume during CarPlay: the volume bar shows over it.
- [ ] Home brings our Home back.

### 3.3 Performance (per moment)

For each moment: reset, do it for ~30 s, capture.
```sh
deploy/collect.sh --label s3-before-home --reset-gfx
# moment: Home idle with music for 30 s
deploy/collect.sh --label s3-home-music --reset-gfx --framestats
# moment: rail page changes, Media page, back
deploy/collect.sh --label s3-pages --reset-gfx --framestats
# moment: knob spins and track changes
deploy/collect.sh --label s3-knob --framestats
# motion moments (docs/MOTION.md "Performance"), one capture each, parked:
# moment: Media (or Apps, Settings) to Home, ten times
deploy/collect.sh --label s3-to-home --reset-gfx --framestats
# moment: Apps grid flings, top to bottom and back, ten times
deploy/collect.sh --label s3-apps-fling --reset-gfx --framestats
# moment: back to Home from Waze full screen (the resume settle), five times
deploy/collect.sh --label s3-resume-settle --reset-gfx --framestats
# moment: a call rings and is answered (a test call), three times
deploy/collect.sh --label s3-call-answer --reset-gfx --framestats
```
- [ ] Each motion capture: 90th percentile frame time under 21 ms (the 47.35 Hz panel's 21.1 ms budget) and under 5 % janky frames. Write the numbers into the session notes.
- [ ] If `s3-to-home` or `s3-apps-fling` misses the budget: the orchestrator builds a temporary APK with the pages' `SharedElementsLayout` replaced by a plain `Box` and repeats both captures (motion review 2026-11-21, perf F4: the shared-element layout's lookahead pass), to decide whether the artwork flight must become a draw-phase flight like the call morph.
- [ ] Cold start (owner's Mac, parked; restarts CLA Home):
  ```sh
  adb shell am force-stop app.clahome
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME
  ```
  Note `TotalTime` (target < 1500 ms).
- [ ] Settings shows SIM data this month (needs the usage grant).

### 3.4 Ignition cycle

- [ ] Ignition off for 30 s (unit in standby or off).
- [ ] Ignition on. Stopwatch: key to our Home.
- [ ] Note how long the boot animation and the stock launcher show.
- [ ] Our Home comes back, Waze back in the panel without pressing HOME (see 1.3 Waze panel), car data live.
- [ ] Screen off from Settings, ignition off/on: the screen state is sensible.
- [ ] Capture:
  ```sh
  deploy/collect.sh --label s3-ignition --minutes 10
  ```
  `checks.txt` shows the MCU broadcasts' sender uid and the power state.
  `dump.txt` shows `power.standby` and the relay state.

### 3.5 Hotspot fallback (H4, away from home Wi-Fi)

- [ ] Once: iPhone hotspot on, unit's Android Wi-Fi settings → join it (owner setup).
- [ ] Away from home: hotspot on → Home status shows "Hotspot".
- [ ] Hotspot off → "SIM". Send to CLA keeps working (relay Listening).

### 3.6 Optional build tests (fast iteration)

- [ ] If the embedded panel works: a test build without `ACTIVITY_EMBEDDING`, installed with `update.sh`. Panel still works? Then drop the permission.
- [ ] If the embedded panel failed: `deploy/install.sh --freeform`, then check freeform z-order and tap-to-restore.

## Stop and roll back if

- The unit doesn't finish booting within 3 minutes after the install.
- Home is black, or "CLA Home keeps stopping" shows again and again.
- Wheel volume, Answer/Hang up or the dashboard stop working.
- The reverse camera doesn't show in R.
- "Car data" stays "No signal" for over a minute with the engine on.
- A call can't be answered or ended.
- Anything about the safety alerts or lockouts looks wrong while moving (park first).

How:
- **A new build misbehaves:** put the previous one back.
  ```sh
  deploy/update.sh --revert
  ```
- **CLA Home must go:** stock launcher back as HOME, our files removed, reboot.
  ```sh
  deploy/rollback.sh
  ```
- **Crash loop, no Mac needed:** 3 crashes in 2 minutes trip CLA Home's safe mode.
  It hands HOME back to the stock launcher by itself (which starts its MainService).
  It stays out of the way until a new APK is installed.
- **The stock launcher is never disabled, hidden or uninstalled.** It is always there to fall back on.
- The boot animation is untouched. Removing it is the LAST step, with the owner (`deploy/bootanim-off.sh`).

## After each session

- [ ] `deploy/collect.sh --label <session>-<moment>` (see each session).
- [ ] Tell the orchestrator the capture folder names.
- [ ] The orchestrator reads `deploy/captures/<time>-<label>/summary.txt` first, then `dump.txt`, `checks.txt`, `logcat.txt`, `gfxinfo.txt`.
- [ ] Add your notes (what you saw, timings) to the session's report.

What `summary.txt` gives:
- versions, install state, unit and process uptime;
- crash count (FATAL EXCEPTION lines for app.clahome) and the crash-guard count;
- janky-frame percentage and the 90th percentile;
- the CAN frame rate, the 0x36 (speed) rate, and the car-data detail;
- speed source, moving and lockouts;
- the relay STATE only, Waze strategy, visualiser, stock service, setup-code state.

## Fast iteration

- New build, same /system files: `deploy/update.sh` (about a minute, no reboot).
  It backs up the active APK, installs as an update of the system app, checks the PRIVILEGED flags and grants, AOT-compiles and restarts.
- Back one build: `deploy/update.sh --revert`.
- `deploy/install.sh` only for the first install, or when /system files change (the privapp whitelist, `--multidisplay`).
  After the reboot, a /data update that is still active is replaced by the same APK (`adb install -r -d`), its flags and grants are verified, and steps 6-8 continue.
- Every build's versionCode is 1000 + the git commit count, so a later build always has the higher code.
- New or rotated Send-to-CLA topic: `deploy/provision-ntfy.sh` (no rebuild).

## Coverage: every DEVICE-VERIFY item from docs/STATUS.md

| STATUS "Still needs the car" item | Where | Evidence |
| --- | --- | --- |
| Waze: ActivityView embedding, touch/pinch forwarding; `activities_on_secondary_displays` | 1.1 dry run, 1.3 Waze panel | install output, `checks.txt` features, `dump.txt` waze.* |
| Waze: landing check reads the stacks; full screen and back without restart; `resizeable` | 1.3 Waze panel | `dump.txt` waze.event, `activities.txt`, `checks.txt` Waze resizeability |
| Waze: works without `ACTIVITY_EMBEDDING`? | 3.6 | a test build via `update.sh`; `dump.txt` waze.active |
| Waze: freeform z-order, tap-to-restore (`--freeform`) | 3.6 (only if embedding failed) | `dump.txt`, `checks.txt` window stack |
| Waze: panel hidden off Home, bounds re-sent on return | 1.3 Home and rail | owner notes, `dump.txt` waze.* |
| Next-turn chip: Waze's real notification text | 2.2 | owner notes, `dump.txt` nextTurn |
| Stock launcher command timings; phone, settings, BT music screens come to the front | 1.3 Calls, Stock screens | owner notes, `logcat.txt` |
| Log origin: stock lines are uid 1000; no "uid unchecked" | 1.2 | `summary.txt` can.detail, `logcat.txt` `( 1000:` |
| MCU broadcasts: `callerUid=1000` | 3.4 | `checks.txt` MCU broadcasts |
| Standby after ACC off: relay Paused, no handoff in standby | 3.4 | `dump.txt` power.standby, relay.state, handoff; `logcat.txt` |
| Car data: 0x36 speed and its rate while driving; the 0x01 byte; GPS blend decision | 2.2, 2.3 | `dump.txt` car.frame.0x36 / 0x01, speed.source; `logcat.txt` frames |
| Car data: range and RPM with the engine running | 1.3 Car card | owner notes, `logcat.txt` 0x35 frames |
| Car data: does 0x37 (ESP/Sport) ever appear? | 1.3 Car card (ESP OFF), 2.2 | `dump.txt` car.frame.0x37 (absent = never) |
| Car data: radar distance scale and arc orientation | 1.3 Car card | owner notes, `logcat.txt` 0x04/0x05 |
| Calls: call-state lines, incoming and outgoing; stock call window duplicate? | 1.3 Calls | `dump.txt` call, `checks.txt` window stack, `logcat.txt` |
| Overlay window: safety banner and volume pill over freeform Waze and ZLink | 2.2, 3.2 | owner notes, `checks.txt` window stack |
| Parked-only guard: `getFocusedStackInfo` works; parked app gives way when moving | 2.1, 2.2 | owner notes, `logcat.txt`, `activities.txt` |
| Stock floating ball: size, shows over HOME | 1.3 Floating ball | owner notes, `checks.txt` window stack |
| Screen off: touch wakes after `main_close_screen`; state after an ACC cycle | 1.3, 3.4 | `checks.txt` power and screen |
| Volume pill: level when audio goes to the amp | 1.3 Steering wheel | owner notes, `checks.txt` STREAM_MUSIC |
| Bluetooth audio: track metadata frames; BT transport while stock BT music has focus | 1.3 Music card | `dump.txt` media.package / media.playing, `logcat.txt` |
| Visualizer: real or silent capture through the amp | 1.3 Music card | `dump.txt` visualizer |
| Spotify: Connect name; pin fallback | 3.1 | owner notes, `dump.txt` handoff |
| Spotify: sign-in on the unit (K5) | 3.1 | owner notes, `dump.txt` versions webview |
| Send to CLA: live ntfy stream over SIM and its keepalive | 2.2, 3.5 | `dump.txt` relay.state, connectivity |
| Send to CLA: the iPhone Shortcut end to end | 1.3 Settings (setup), 2.1, 2.2 | owner notes, `dump.txt` relay.state |
| Send to CLA: QR scannable on the real screen at 280 px | 1.3 Settings | owner notes (never a screenshot) |
| CarPlay: does ZLink auto-launch when the phone connects? | 3.2 | owner notes, `activities.txt`, `logcat.txt` |
| SIM data usage: `READ_NETWORK_USAGE_HISTORY` grant, NetworkStatsManager totals | 3.3 | `package.txt` granted lines, owner notes |
| Boot: does the MTK boot animation honour `debug.sf.nobootanimation`? | Not in sessions 1–3: the LAST step, with the owner (H7) | `checks.txt` property (read only) |
| Boot: how long the stock launcher flashes | 1.2, 3.4 | owner stopwatch, `checks.txt` boot timing |
| Performance: cold start, 60 fps, CPU and memory, the two logcat children | 3.3 | `gfxinfo.txt`, `meminfo.txt`, `top.txt`, `checks.txt` processes |
| Deploy guard: the permission-level output the privileged check parses | 1.1 dry run | install output ("Every privileged permission … whitelisted") |
| Brightness: is the backlight Android-driven? | 1.3 Settings | `checks.txt` mScreenBrightnessSetting before/after |
