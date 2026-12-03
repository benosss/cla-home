# CLA Home: visual design spec (final v2, approved by the owner; tokens refined by v3)

The approved mocks live in the owner's Claude doc ("Final design (v2)" tab). This file is the build reference.
**All sizes are physical px on the 1920×720 screen.** The device density is 240, so implement with a helper `Px(n) = (n / displayMetrics.density).dp` (equivalently n/1.5 dp) so the layout matches pixel for pixel.

**v3 refinement** (docs/DESIGN-v3.md, branch `design/v3`): one typeface (D-DIN) on a five-step type scale, three corner
radii, metal only on the play button and the active rail item, no box around the clock and weather, no middle-dot
strings, plain-language copy. Layout geometry is unchanged. The tokens below are the v3 ones and the page sections
give v3 sizes; where a v2 number differs it is noted. In code: `ui/theme/Tokens.kt`.

## Tokens

| Token | Value |
| --- | --- |
| Background (piano black) | `#060608` |
| Card (console) | `rgba(17,17,21,0.86)`, border 1 px `rgba(255,255,255,0.08)`, radius 28, padding 32 |
| Ink (primary text) | `#FFFFFF` |
| Sub (graphite: units, captions, secondary text) | `#A1A1A6` (never darker; ≥ 6.5:1 on cards) |
| Silver (icons, bars) | `#E6E8EB` |
| Metal (brushed aluminium, the ONLY accent) | vertical gradient `#F5F6F8 → #AEB3BB`; content on metal = `#0B0B0D`. **Only on the play button and the active rail item** ("metal means press here"). |
| Control surface | `rgba(255,255,255,0.07)`: buttons and other controls inside a panel |
| Selected surface | `rgba(255,255,255,0.16)`: the playing source, the chosen option, shuffle/repeat on (never metal) |
| Outline | 2 px `rgba(255,255,255,0.24)`: outline icon buttons (the heart on Media) |
| OK | `#34D399` (chip bg = 12% alpha) |
| Warning | `#F59E0B` |
| Critical | `#EF4444`; critical surface `#3A0D0D` |
| Night (low beam) | whites `#E0E0E0`, silver `#D9DBDE`, metal `#E0E0E0 → #A2A7AF` |
| Font | **D-DIN** (Datto, SIL OFL 1.1; bundled, docs/THIRD_PARTY.md), Regular 400 and Bold 700 only. D-DIN Condensed Bold for the clocks. Never weight < 400 (it blurs on black at night). |
| Fixed-width figures | For anything that changes (clocks, timers, speeds, distances, trip values). D-DIN has no `tnum`, so digits get letter spacing up to the widest digit (`tabularFigures` in Tokens.kt). |
| Radii | Panel 28 · control inside a panel 20 · full pill only for status chips. The transport row's buttons are circles. |
| Minimum text | 22 px anywhere (the smallest role is 24) |
| Touch targets | ≥ 80×80 px (rail 80×80, transport 88×88, play 92, map button 80) |

**Type scale** (The Elements of Typographic Style's 16/18/24/36/60 pt × 1.5). Every text uses one of these roles;
no call site sets a size.

| Role | Size | Face | Used for |
| --- | --- | --- | --- |
| Clock | 90 | D-DIN Condensed Bold, fixed-width figures | The Home clock |
| Big | 54 | D-DIN Bold | Track title on Media, next-turn distance, trip numbers on the Car page, the caller on the call card |
| Title | 36 | D-DIN Bold | Song title on Home, car stats, overlay titles, page and card titles |
| Body | 27 | D-DIN Regular (Bold for emphasis) | List rows, buttons, status rows |
| Secondary | 24 | D-DIN Regular, graphite | Units, artist, captions, hints, labels |
| Rail clock | 27 | D-DIN Condensed Bold, fixed-width figures | The clock at the top of the rail |

The accent colour NEVER changes with the song. Only the music card tint, the visualiser bars and the background glow follow the album art.

## Global layout

- Screen padding 24, gaps 24, height 672 usable.
- **Left side rail** (left edge, owner decision): width 112, a card container.
  - **Five icon-only items**, no labels: Home, Media, Phone, Car, Apps.
  - Each item 80×80, radius 20 (v2: 26), icon 34 px, stroke 2.
  - The active item is a metal pill with a `#0B0B0D` icon. Inactive icons are silver.
  - Vertical padding 36, items spaced evenly (space-between).
  - On every page except Home, show the rail clock (27 px D-DIN Condensed Bold, fixed-width figures) at the top of the rail.
- **Background:** `#060608` plus three soft blobs in the song's colours (c1, c2, c1) drifting slowly behind the cards.
  - Blob sizes 760 / 680 / 560 px, base positions as in the mock (top-centre-left, middle-right, lower-left).
  - Soft edge equivalent to blur 140 px.
  - Opacity for blob 1: 0.39 parked, rising linearly to 0.47 at 126 km/h and above (owner decision 2026-11-21, REQUIREMENTS A3; the mock's `min(0.6, 0.42 + v/700)` was too faint on the panel); ×0.75 for blob 2, ×0.45 for blob 3 (v = speed km/h).
  - Motion: phase `p += 0.045 × (1 + v/30)` per 120 ms (implement as continuous time: dp/dt = 0.375 × (1 + v/30) per second).
    - blob1 offset = (sin p · 240, cos 0.78p · 130) · amp
    - blob2 offset = (cos 0.9p · 280, sin 1.1p · 150) · amp
    - blob3 offset = (sin(0.66p+1) · 200, cos p · 110) · amp
    - amp = 1 + v/160
  - Colour change on track change = 1.5 s crossfade.
  - Parked = gentle drift (it never stops while the screen is on).
  - Night (low beam on): glow = 0.75 × the day value (0.29 parked, 0.35 at most).
  - No real blur on API 28: draw radial gradients with alpha falloff into a small offscreen bitmap (e.g. 1/8 scale) and scale up. Keep it under ~2 ms/frame.
- **Text is never tinted by album colours.** Tint behind text stays dark (relative luminance ≤ 0.06).

## Home (default HOME screen)

Order left→right: rail 112 · info column 400 · music card 560 · Waze panel (fills the rest ≈ 728).

**Info column**, two halves each (672−24)/2 = 324 tall:
1. **Time and weather, with no box** (v3): directly on the background and the drifting glow, text inset 32 so it
   lines up with the car card's text below.
   - Status line, secondary: signal bars (4 bars, 4 px wide, 6/10/14/18 tall) + connection label ("SIM 4G" / "Wi-Fi" / "Hotspot" / "Offline"), then, as a separate item, a phone icon + the phone's name. No middle dot.
   - Clock: 90 px D-DIN Condensed Bold, fixed-width figures.
   - Date, secondary ("Friday, 20 November").
   - Weather row at the bottom of the half: icon 46 silver · temperature, title role (the car's outside temp from CAN when available, else weather) · condition, body in silver ("Partly cloudy").
   - Weather source: Open-Meteo (no key) by GPS location; cache 30 min; offline-safe.
<<<<<<< HEAD
2. **Car card** (keeps its box: it turns red or amber as one unit):
   - Header: "CLA 180" body bold + status pill on the right (secondary bold, the only full pill). States: green "All closed" / red "Door open" (+ which) / amber "Low tyre".
   - Body, centred under the header: top-down car outline 62×142 (doors highlighted red when open) + 2×2 stats grid.
   - Stats: label secondary, value title role with fixed-width figures, unit secondary on the same baseline. Range `512 km` · average speed `34 km/h` in the fuel slot (this car reports no fuel, B6) · Climate `21.5°` · 4th slot: Tyres `OK` if TPMS is supported, else Trip time.
=======
2. **Car card**:
   - Header: "CLA 180" 24/600 + status pill on the right (20 px). States: green "All closed" / red "Door open" (+ which) / amber "Low tyre".
   - Body: top-down car outline 62×142 (doors highlighted red when open) + 2×2 stats grid.
   - Stats: label 22 sub, value 30/600, unit 20 sub. Odometer `70,129 km` (Range `512 km` instead if the car ever reports one) · Fuel `6.4 L/100` (Avg speed `34 km/h`, or a 24/600 grey reason such as `Parked`, when there is no fuel field) · Climate `21.5°` · 4th slot: Tyres `OK` if TPMS is supported, else Trip time.
>>>>>>> main

**Music card** (560 wide):
- Background `linear-gradient(165°, c1@33% 0%, c2@12% 42%, rgba(14,14,18,0.92) 72%)`, border 1 px `rgba(255,255,255,0.10)`.
- Source row, secondary: app dot (Spotify `#1ED760`, YT Music `#FF0033`) + app name.
- Album art 200 tall, full width, radius 20, soft shadow in c1.
- Visualiser: 40 bars, 8 px wide, max 44 tall, gradient c2→c1, opacity 0.9, margin-top 18. Energy scales with speed: `energy = 0.45 + 0.55·min(1, v/100)` multiplies the bar amplitude (on top of the real audio levels).
- Title, title role (single line, ellipsis); artist, secondary.
- Progress: 4 px track `rgba(255,255,255,0.16)`, fill silver. Display-only on Home (no thumb).
- Transport row, bottom-centred, gap 56: previous (88 hit area, 48 icon), play/pause (92 metal circle, 38 icon `#0B0B0D`), next (88/48). No shuffle or repeat on Home.
- After a Spotify handoff: show "Continued from iPhone" in the source row for 4 s.
- Empty state (nothing playing): neutral grey card with "Nothing playing" and buttons to open Spotify and YT Music.

**Waze panel**: card radius 28, padding 0, hosting the live Waze app. Our only overlay is an expand button (80×80, radius 20, `rgba(10,10,12,0.88)`, top-right inset 24) that opens Waze full screen. Waze draws its own banner, ETA and controls.

## Media page (rail: Media active)

Rail · Sources card 360 · Now-playing card 840 · Up-next card (rest).
- **Sources** (no "Sources" heading: the list explains itself):
  - Rows 100 tall: bare icon 34, label body bold, subtitle secondary. The playing source's row has the selected surface (radius 20); never metal.
  - Sources and their subtitles: Spotify and YT Music ("Playing" / "Paused" / "Not playing" / "When parked"), Car radio ("Opens the car's radio"; the original Audio 20 screen via `changeMenu main_original`), Bluetooth ("Audio from your phone"; stock BT music via `media_bluetoothmusic`).
- **Now playing:**
  - Art 300×300 radius 20 · title, big role (two lines at most; a two-line title takes the album's line) · artist and album, secondary · heart: an outline icon button 80×80 (filled white heart when liked).
  - Visualiser 64 bars, 84 tall · progress 4 px with 16 px thumb (seekable only when parked) · times, secondary with fixed-width figures.
  - Transport: shuffle 30, prev 42, play 96, next 42, repeat 30, gap 64. Shuffle/repeat on = the selected surface.
  - Same song-coloured card tint as Home.
- **Up next:**
  - Next-turn chip at the top while navigating: 88 tall, radius 20, turn icon 40, distance big role with fixed-width figures, street secondary. Source: Waze notification, if available.
  - Then "Up next" (secondary) and max 4 queue rows (title body bold, artist secondary), from the session queue if exposed. 64 px thumbnails (radius 20) only when the app shares artwork.

## Car page (rail: Car active)

- **Left card (720 wide):**
  - "CLA 180", title role.
  - Status lines, body: green check "Doors, boot and bonnet closed", or a red list of what is open; amber items for warnings.
  - Large top-down car (172×360) with doors, boot and bonnet highlighted when open.
<<<<<<< HEAD
  - Tyre values only if TPMS is supported: four separate wheel readings ("FL 2.4"), no middle dots.
  - "Camera views" (secondary) over four 92×80 buttons, radius 20.
  - Bottom row: two buttons (84 tall, radius 20, control surface): **Cameras** (opens 360 views: front/left/right/rear via `changeMenu open360`, `360left`, …) and **Original screen** (`main_original`).
- **Right column:**
  - **Trip card:** a 3×2 grid of label secondary / value big role with fixed-width figures / unit secondary on the same baseline. Range km, Average fuel L/100 km (only if reported), Average speed km/h, Odometer km, Outside °C, Trip time h:mm.
  - **Status card:** 3×2 flat, read-only rows: a bare icon (no tile behind it), label secondary, value title role. Seatbelt, Handbrake, Lights, Climate, ESP, Gear (P/R/D from CAN), Sport.
=======
  - Tyre values only if TPMS is supported.
  - Bottom: one full-width button (84 tall, radius 24, `rgba(255,255,255,0.07)`): **Original screen** (`main_original`). No camera buttons: this car has no accessible cameras (owner decision 2026-11-21, REQUIREMENTS B2).
- **Right column:**
  - **Trip card:** a 3-column grid of label 22 sub / value 44/600 / unit 20 sub. Range km (only once a nonzero range is reported), Odometer km (grouped digits), Average fuel L/100 km (only if reported), Average speed km/h (or a one-word reason in 30/600 grey, e.g. "Parked"), Outside °C, Trip time h:mm.
  - **Status card:** 3×2 flat, read-only rows (no tile background): icon in a 52 px soft square, label 22 sub, value 28/600. Seatbelt, Handbrake, Lights, ESP, Gear (P/R/D from CAN), Sport.
>>>>>>> main
  - Hide rows the car doesn't report.

## Phone page (rail: Phone active)

Not mocked; keep it consistent and minimal:
- Large "Open phone" (stock BT phone UI via `changeMenu main_phone`): a plain control (120 tall, radius 20), not metal. While moving and not on a call: "Open phone when parked" with a lock.
- Last 6 calls from the BT protocol, if decodable (name or number, time, direction icon). Tapping one opens the stock phone page.
- During a call, this page shows the active call card.

## Apps page (rail: Apps active)

<<<<<<< HEAD
Grid of large tiles (icon 96, label body bold, tile ≥ 200×180, panel radius 28):
- Waze (full screen), Spotify, YT Music, CarPlay (ZLink; disabled with a hint if hidden/not installed), Google Maps, Play Store.
=======
Grid of large tiles (icon 96, label 24, tile ≥ 200×180):
- Waze (full screen), Spotify, YT Music, CarPlay (ZLink; "Starting CarPlay…" while it is unhidden and opened, disabled with a hint if not installed), Google Maps, Radio (the car's own radio screen), Play Store, then the owner's apps (own icon on a standard plate), then Settings.
>>>>>>> main
- **Settings** (ours): Sound (opens stock EQ via `changeMenu main_setting` for now), Brightness, Screen off (`main_close_screen`), Spotify account (sign in/out), Mercedes system settings (stock), About/diagnostics (data-source health: log reader status, last frame time, Waze host strategy, Visualizer status).
- While moving, tiles that open full-screen app UIs show a lock badge and don't open (Waze full screen is allowed).

## Overlays (Home and every page)

- **Incoming/active call:**
  - A card over the music column (left 520 px from the screen edge, top 48, width 640, radius 28, `rgba(24,24,28,0.97)`).
  - Avatar 112: a neutral disc (selected surface) with initials, title role; not metal · "Incoming call" / "Calling…" secondary · name, big role · number, secondary.
  - Buttons 110 tall, radius 20, labels body bold: Decline (`#EF4444`, left) and Answer (`#22C55E`, right).
  - An answered call is a compact banner in the banner slot: avatar 72, name title role, "On call" and its timer as two items (fixed-width figures), Hang up 220×88.
  - Dim only x < 1168 (`rgba(0,0,0,0.5)`). **Never dim or cover the Waze panel.**
  - The buttons trigger the stock BT service (simulate via the stock key path, or `changeMenu main_phone` if direct control isn't available). Document what's possible.
<<<<<<< HEAD
- **Safety alert while moving** (door/boot/bonnet open, belt off, handbrake on):
  - Banner from x=160 to x=1144, top 24, height 112, radius 28.
  - Surface `#3A0D0D`, 2 px red border plus a 10 px red left edge. Red warning icon 56; text title role, white ("Rear left door open"); subline secondary size ("You're moving at 32 km/h").
  - Stays until resolved. No flashing.
- **Warning** (low tyre, lights left on when parked): same position, surface `rgba(40,28,6,0.96)`, 2 px amber border, text title role + secondary, dismiss ✕ 84×84 (radius 20). After dismissal, the Home car card stays amber.
- **Climate feedback:**
  - Read-only card covering the info column (x 160–560, top/bottom 24).
  - "Climate" title role; "Left"/"Right" secondary with temps, big role with fixed-width figures; fan icon + 5 bars; the settings as separate lines, body in silver: "Auto", "A/C on", "Recirculation off" (or "Climate off").
  - Hides 4 s after the last change.
- **Volume:** a vertical panel 104 wide on the right edge (top 152, bottom 110, radius 28), with the value (title role, fixed-width figures), a silver level bar (v2: metal) and a speaker icon. Hides 1.5 s after the last change.
=======
- **Alerts and the climate card** (owner decision 2026-11-21: "centered on the screen but not in the way of anything important"): one compact pill, 760 × 80, fully rounded, top 16.
  - Centred horizontally in the part of the screen without the map: on Home between the rail and the Waze panel (x 272–1032), on every other page across the whole screen (x 580–1340). It ends at y 96, above the Home clock's digits (y 104), and on Home it never reaches the Waze panel (G3).
  - Over another app in front (Waze or CarPlay full screen) the safety pill uses the screen-centred slot, clear of Waze's next-turn card (top left) and ETA bar (bottom).
- **Safety alert while moving** (door/boot/bonnet open, belt off, handbrake on): surface `#3A0D0D`, 3 px red border, red warning icon 44, text 32/700 white ("Rear left door open"), speed 26/600 pink at the right end ("32 km/h"). Stays until resolved. No flashing.
- **Warning** (low tyre, lights left on when parked): surface `rgba(40,28,6,0.96)`, 2 px amber border, amber icon 40, "Title · detail" on one line (30/700 + 24 sub), dismiss ✕ 56 circle inside an 80 × 80 target at the right end. After dismissal, the Home car card stays amber.
- **Route from iPhone**: green 2 px border, navigation icon in a 52 circle, "Route from iPhone · destination" on one line.
- **Climate feedback:** read-only, in the same pill: fan icon + 5 bars, "L 21.5°  R 22°" (36/600; grey when the system is off), then a 24 silver line "AUTO · A/C on · Recirc off". Hides 4 s after the last change.
- **Active call banner:** keeps its slot (x 160–1144, top 24, height 112).
- **Volume:** a vertical pill 104 wide on the right edge (top/bottom 110), with value 34/700, a metal fill bar and a speaker icon. Hides 1.5 s after the last change.
>>>>>>> main
- **One overlay at a time; queue by priority** (see SPEC §7).

## Motion and lockouts

- **Moving** = speed > 5 km/h.
- While moving: no video, no keyboard, lists ≤ 6 rows, Media seek disabled, Apps tiles locked except Waze.
- Screen transitions: 200 ms fade/slide, no bouncy springs.
