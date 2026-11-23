# Round 3: the final Home (owner decisions 2026-11-21/22)

Source of truth for the look: the "Final Home" tab of the design doc (sections 1-5, 8-9). This file is the
build spec. docs/REQUIREMENTS.md still wins where it is stricter, except where an owner decision below
overrides it (record each override in REQUIREMENTS with the date).

All sizes are px on the 1920x720 panel (density 240, 1 dp = 1.5 px). The v2 look stays: near-black panels,
silver/white text, system sans (Roboto). No D-DIN, no condensed type, no v3 styling.

## 1. Layout (unchanged frame, rail on the right)

Padding 24, gaps 24. Left to right:
- info column 400 wide: clock/weather card 288 tall over car card 360 tall;
- music card 560 x 672;
- Waze panel 728 x 672 (never animated, never covered except by reverse);
- icon rail 112 x 672 on the RIGHT edge.

## 2. Rail

Rail stays 112 wide. Buttons 96 x 96, corner radius 30, icons 46 px (were 80 / 34). Padding 36 top/bottom,
buttons spaced evenly. Active tab = the existing metal pill (light gradient, dark icon). Waze width unchanged.

## 3. Clock / weather card (400 x 288)

Three rows spread evenly (space-between), padding 26 vertical / 32 horizontal:
1. status row: signal bars + "SIM 4G · iPhone" style connection text, 22 px, secondary colour;
2. time 84 px, weight 600, letter-spacing -3 px, line-height 1; date under it 24 px secondary, 6 px gap;
3. a 1 px divider (white 8 %) with 16 px below it, then the weather row: icon 44, temperature 44 px weight 600,
   condition 24 px; gaps 16.

## 4. Car card, option C (400 x 360)

Normal (everything closed):
- top row (112 tall): left = a 44 px round green badge (#34D399 at 14 % fill, check icon) over "All closed"
  26 px semibold; right = "Auto" (climate mode) 22 px secondary over the set temperature, e.g. "21.5°",
  52 px semibold, letter-spacing -1.
- bottom row: three round toggles, 88 px circles, each with a 22 px label under it:
  Wi-Fi, Data (mobile data), Bluetooth (phone BT). On = white 92 % fill with a dark icon and white label;
  off = white 5 % fill, 2 px white-16 % border, grey icon and label. Phone BT keeps today's behaviour (the
  stock launcher owns the RDA chip, so the control opens the stock phone screen).
- No odometer, trip or average speed here any more: they move to the Car page (section 7).

Anything open (any door, the boot or the bonnet):
- the card switches to the full top-down car outline (about 290 px tall) with each open part drawn open and
  in amber #F59E0B; the card gets a 2 px amber border and a warm dark fill rgba(30,22,8,0.92);
- the climate number stays top right;
- the right column reads: alert icon, then "<Part>" / "open" in amber, then its location in secondary text.
  Right-hand drive: the DRIVER door is FRONT RIGHT, the passenger door front left. One part open:
  "Driver door / open / Front right". Several open: "2 doors open" (or "Boot and 1 door open") with every
  open part amber in the drawing.
- Closing everything returns to the normal card with the standard state-change motion (MOTION.md), never a
  blink.

## 5. Music card V1 (560 x 672), something playing

Padding 28. Top to bottom:
1. art 160 x 160 (radius 18) + title 38 px weight 600 (one line, ellipsis) + artist 26 px secondary +
   visualiser (22 bars, 30 tall) 16 px under the artist;
2. progress bar (4 px) 20 px below;
3. transport 20 px below (previous / play-pause 92 px metal button / next, gap 56);
4. flexible space;
5. chip switcher: "Up next", "Recent", "Playlists" (NOT "Top songs"). Chips 60 tall, padding 0 22, radius
   30, 22 px text, gap 10. Active: white 16 % fill, 1.5 px white-30 % border, weight 600, white text.
   Inactive: transparent, 1.5 px white-14 % border, secondary text;
6. covers row 16 px below the chips: 4 covers, 116 px square (radius 14), spread across the card width;
   under each: title 22 px weight 600, at most 2 lines (about 53 px box), artist/subtitle 22 px secondary,
   1 line, ellipsis. Never break a word in the middle: wrap at word boundaries, ellipsize the overflow.
- NO source label (the old "• Spotify" line at the top is gone).

What the chips show:
- Up next: the playing app's queue (media-session queue, existing UpNext). Tapping an item skips to it.
- Recent: the owner's Spotify recently played tracks (Web API GET /v1/me/player/recently-played,
  de-duplicated by track, newest first).
- Playlists: the owner's own playlists (GET /v1/me/playlists). Cover = the playlist image Spotify returns;
  subtitle "N songs".
- Tapping a Recent or Playlist cover plays it ON THE CAR at once (owner has Spotify Premium): Web API
  PUT /v1/me/player/play on the unit's Spotify device (uris for a track, context_uri for a playlist),
  transferring playback to the car if needed; fallback when the Web API call can't run = a spotify: deep link
  (spotify:track:… / spotify:playlist:…) into the unit's own Spotify app.
- NO LOCKING WHILE MOVING (owner decision 2026-11-21): the passenger may switch chips and tap covers while the
  car moves. This overrides the A12-style lockout for this card only. Record it in REQUIREMENTS.
- Extra scopes need a fresh consent (user-read-recently-played, playlist-read-private,
  playlist-read-collaborative, user-modify-playback-state, user-read-playback-state). When a list can't load
  because the token lacks a scope or the account is signed out, that chip shows a short "Sign in to Spotify
  to see this" line with a button to the existing sign-in flow, never an error dump.
- Lists are cached (last good copy shown at once, refreshed in the background, on chip open and on track
  change at most once a minute). Offline shows the cached copy quietly.
- Cover images: fetched off the main thread, downscaled to the drawn size, memory + small disk cache.

## 6. Music card, nothing playing

- Header: "Nothing playing" over "Tap a cover to play"; the Spotify and YouTube Music buttons top right.
- Chips: Recent (selected by default) and Playlists only; no Up next without a queue. Chips 14 px below the
  header.
- Six big covers, 136 px, in a 3 x 2 grid, row gap 12, 16 px below the chips, each with a small play badge
  and title/subtitle under it (same 2-line rule).
- Glow: neutral grey blobs (#4A4F5A and #353943) instead of song colours.

## 7. Car page

Gets the odometer, trip and average speed that left the Home car card (reuse the existing values/formatting).

## 8. Background glow: soft blobs (owner pick 2026-11-22)

Keep today's BlobBackground exactly (three soft blobs, same paths, phase rate 0.375 x (1 + v/30), amplitude
1 + v/160, weights 1 / 0.75 / 0.45). Change only the strength:
- MediaMotion.MIN_GLOW = 0.42 (parked), MAX_GLOW = 0.55 reached at GLOW_FULL_SPEED_KMH = 126 and above,
  linear in between; night = 0.75 x day (0.315 .. 0.41).
- Update the KDoc, DESIGN/REQUIREMENTS A3/A11 numbers and every test that pins the old 0.39 / 0.47
  (ArtColorsAndBandsTest, UiRulesTest and any other).

## 9. Test data and goldens

Fictional names only (e.g. "Ocean Static" by "Tidewater"; covers "Night Drive", "Coastline", "Slow Burn",
"Paper Moons"; playlists "Drive Home" 38 songs, "Sunday Slow" 21, "Road Mix" 64, "Focus Hour" 15). No real
places, people, numbers or track titles. Re-record the Home goldens (normal, door open, nothing playing, each
chip) and LOOK at every one before committing.

## 10. Standby recovery (seen on the car 2026-11-22)

What happens: when the car's MCU signals standby (the stock launcher logs
`MainService: listenlogread<<<onEnterStandbyMode`, then `readyToStandby` / `ENTERACC: enterAcc`), the stock
launcher (com.touchus.benchilauncher) force-stops third-party apps: ActivityManager logs
`Killing <pid>:app.clahome/u0a91 (adj 0): stop app.clahome` and removes Waze's activity, then the stock
Launcher activity is the resumed activity. Our services restart (CarCoreService after ~11 s) and HomeActivity's
process restarts, but the stock launcher STAYS in front, so the owner sees the stock menu when the screen comes
back (this also happened after a morning start). HOME still resolves to app.clahome/.HomeActivity, so a HOME
press brings us back.

Wanted: after a standby/wake cycle, CLA Home is in front again without a key press.
- Detect the standby end from the same stock-launcher log stream the car layer already reads (find the
  matching "leave standby"/ACC-on lines in docs/car-data.md or the log; if none exist, treat "our process or
  CarCoreService started within N s of an onEnterStandbyMode line" as the wake signal).
- On wake, if the stock launcher is the resumed activity and the owner did not open it on purpose (the
  Mercedes tile / "Original screen" button sets a recent-intent flag), bring HomeActivity to the front once,
  keeping the current page. Never fight the owner: at most once per wake, never while a call or reverse is
  active, never by disabling or patching the stock launcher.
- Unit tests for the sequence (standby line -> kill -> restart -> one bring-to-front; owner-opened stock screen
  -> no bring-to-front).

### 10a. Standby facts from the car (added 2026-11-22 ~13:00 by the car-test thread, from a live logcat)

- Ignition off -> `listenlogread<<<onEnterStandbyMode`, `>>> readyToStandby`, `ENTERACC: enterAcc`. The stock
  `MainService.enterAcc()` then: saves its media type only if a stream is active; takes main audio focus;
  sends the broadcast `com.unibroad.mcu.enterStandbyMode` (a manifest receiver in app.clahome is BLOCKED:
  "Background execution not allowed", so register it at runtime from a running component);
  `stopOtherAPP()` force-stops EVERY non-stock task (`Force stopping app.clahome ... from pid <stock>`, also
  Waze and Spotify); then shows its own Launcher.
- ActivityManager restarts our process at once (`Start proc ...:app.clahome for activity .HomeActivity`), but
  the stock Launcher stays the resumed activity.
- Ignition on -> `onCarBaseInfo ... iAccOpen=true`, then `ENTERACC: wakeUpFromAcc` ... `wakeUpFromAcc end`
  (about 3 s later), then `ENTERACC: VariableManage.musicType = N` (~1.5 s after that). Use `wakeUpFromAcc end`
  (or iAccOpen false->true) as the wake signal. Wait about 2 s after it, then bring HomeActivity to the front
  once.
- Seen at 10:59, 12:32 (an 8 s off/on) and 12:45 today. Before any config change, so this is not a regression.
- Waze is force-stopped too, so after wake it cold-starts. The fix/r2 cold-start fix must hold here.

### 10b. The stock media restore (added after car test 2026-11-23)

- At boot and about 1.5 s after each wake, the stock `recoverMedia` logs `ENTERACC: VariableManage.musicType = N`.
  With 5 (music was playing at the ACC off, or a third-party app took focus after it) it reopens its saved
  `packageName` full screen. On 12-23 that was the unit's FM radio app (opened from Recents after an ACC off), which
  also took the audio focus. The FM app is now disabled on the unit (`pm disable-user`; `pm enable` undoes it).
- CLA Home reads the `ENTERACC` tag too: a live `musicType = 5` line arms `WakeRecovery` (checks at 3 s and 8 s).
  During a restore the app in front is not the owner's choice, so Home comes back over it (not over CarPlay, a call,
  reverse or a stock screen the owner opened), and the music resumes with the card's play if nothing plays.
- The music card's car-audio hint is gone: the canbox reports Radio even on AUX.
