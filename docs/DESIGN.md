# CLA Home: visual design spec (final v2, approved by the owner)

The approved mocks live in the owner's Claude doc ("Final design (v2)" tab; round 3 in its "Final Home" tab). This file is the build reference.
Round 3 (the final Home: rail 96/46, clock/weather card, car card option C, music card V1 with chips, soft-blob glow, standby recovery) is specified in [docs/ROUND3.md](ROUND3.md); the sections below are updated to match it.
**All sizes are physical px on the 1920×720 screen.** The device density is 240, so implement with a helper `Px(n) = (n / displayMetrics.density).dp` (equivalently n/1.5 dp) so the layout matches pixel for pixel.

## Tokens

| Token | Value |
| --- | --- |
| Background | `#060608` |
| Card | `rgba(17,17,21,0.86)`, border 1 px `rgba(255,255,255,0.08)`, radius 28, padding 32 |
| Ink (primary text) | `#FFFFFF` |
| Sub (secondary text) | `#A1A1A6` (never darker; ≥ 6.5:1 on cards) |
| Silver (inactive icons, bars) | `#E6E8EB` |
| Metal (the ONLY accent) | vertical gradient `#F5F6F8 → #AEB3BB`; content on metal = `#0B0B0D` |
| OK | `#34D399` (chip bg = 12% alpha) |
| Warning | `#F59E0B` |
| Critical | `#EF4444`; critical surface `#3A0D0D` |
| Font | system sans (Roboto on device). Weights 400/600/700. Never weight < 400 (it blurs on black at night). |
| Minimum text | 20 px anywhere visible while driving; 22–26 px for secondary data; ≥ 40 px for primary values |
| Touch targets | ≥ 80×80 px (rail 96×96, transport 88×88, play 92, map button 80) |

The accent colour NEVER changes with the song. Only the music card tint, the visualiser bars and the background glow follow the album art.

## Global layout

- Screen padding 24, gaps 24, height 672 usable.
- Every page, left to right: the page content (x 24–1760, 1736 wide), then the rail (x 1784–1896). The geometry lives in `ui/theme/Tokens.kt` (`CONTENT_X`, `CONTENT_RIGHT`, `RAIL_X`, `WAZE_X`, …).

```
x: 24        424 448        1008 1032                 1760 1784  1896
   | info col |   | music card |   | Waze panel       |   | rail |
   |   400    |24 |    560     |24 |      728         |24 | 112  |
```

- **Right side rail** (right edge, nearest the driver in this right-hand-drive car; owner decision 2026-11-21, it was on the left before): width 112, a card container.
  - **Five icon-only items**, no labels: Home, Media, Phone, Car, Apps.
  - Each item 96×96, radius 30, icon 46 px, stroke 2 (owner decision 2026-11-22; they were 80×80, 26, 34).
  - The active item is a metal pill with a `#0B0B0D` icon. Inactive icons are silver.
  - Vertical padding 36, items spaced evenly (space-between).
  - On every page except Home, show a 26 px / 600 clock at the top of the rail.
- **Background:** `#060608` plus three soft blobs in the song's colours (c1, c2, c1) drifting slowly behind the cards.
  - Blob sizes 760 / 680 / 560 px, base positions as in the mock (top-centre-left, middle-right, lower-left).
  - Soft edge equivalent to blur 140 px.
  - Opacity for blob 1: 0.42 parked, rising linearly to 0.55 at 126 km/h and above (owner pick 2026-11-22, REQUIREMENTS A3; the mock's `min(0.6, 0.42 + v/700)` was too faint on the panel); ×0.75 for blob 2, ×0.45 for blob 3 (v = speed km/h).
  - Motion: phase `p += 0.045 × (1 + v/30)` per 120 ms (implement as continuous time: dp/dt = 0.375 × (1 + v/30) per second).
    - blob1 offset = (sin p · 240, cos 0.78p · 130) · amp
    - blob2 offset = (cos 0.9p · 280, sin 1.1p · 150) · amp
    - blob3 offset = (sin(0.66p+1) · 200, cos p · 110) · amp
    - amp = 1 + v/160
  - Colour change on track change = 1.5 s crossfade.
  - Parked = gentle drift (it never stops while the screen is on).
  - Night (low beam on): glow = 0.75 × the day value (0.315 parked, about 0.41 at most).
  - No real blur on API 28: draw radial gradients with alpha falloff into a small offscreen bitmap (e.g. 1/8 scale) and scale up. Keep it under ~2 ms/frame.
- **Text is never tinted by album colours.** Tint behind text stays dark (relative luminance ≤ 0.06).

## Home (default HOME screen)

Order left→right: info column 400 (x 24) · music card 560 (x 448) · Waze panel 728 (x 1032–1760) · rail 112 (x 1784).

**Info column** (round 3, owner decision 2026-11-22): the clock/weather card 288 tall over the car card 360 tall (`Tokens.CLOCK_CARD_H`, `Tokens.CAR_CARD_H`).
1. **Clock / weather card** (400 × 288, `ui/home/ClockCard.kt`): padding 26 vertical / 32 horizontal, three rows spread evenly (space-between):
   - Status row 22 px sub: signal bars (4 bars, 4 px wide, 6/10/14/18 tall) · connection label ("SIM 4G" / "Wi-Fi" / "Hotspot" / "Offline") · "·" · phone name or "iPhone" when connected. A tap opens the quick controls.
   - Time 84 px / 600, letter-spacing −3, line-height 1; date 24 px sub ("Friday, 20 November") 6 px under it.
   - A 1 px divider (white 8 %) with 16 px below it, then the weather row: icon 44 silver · temperature 44 px / 600 (the car's outside temp from CAN when available, else weather) · condition 24 px ("Partly cloudy"); gaps 16.
   - Weather source: Open-Meteo (no key) by GPS location; cache 30 min; offline-safe.
2. **Car card, option C** (400 × 360, padding 28, `ui/home/CarCard.kt`):
   - Normal: a top row 112 tall: left, a 44 px round badge (`#34D399` at 14 %, check icon) over the status 26/600 ("All closed"; amber alert badge for a warning such as "Low tyre"; grey before data or "No signal" when stale); right, the climate mode 22 sub ("Auto", "Manual" or "Climate") over the driver's (right, RHD) set point 52/600, letter-spacing −1 ("21.5°", "Off", "—"). Bottom row: three round toggles, 88 px circles with a 22 px label under each: Wi-Fi, Data, Bluetooth. On: white 92 % fill, dark icon, white label. Off: white 5 % fill, 2 px white-16 % ring, grey icon and label. Unavailable 40 % opacity, switching 70 %. Bluetooth opens the stock phone screen (the stock launcher owns that radio).
   - Anything open (a door, the boot or the bonnet, live data only): the top-down car outline (132 × 276) with every open part swung open and amber `#F59E0B`; a 2 px amber border and a warm fill rgba(30,22,8,0.92); the climate stays top right; under it an amber alert icon, "<Part>" / "open" 26/600 amber and the place 22 sub ("Driver door / open / Front right": RHD, the driver's door is front right; "Passenger door" front left; "Rear door" rear left/right; "Boot" rear; "Bonnet" front). Several: "2 doors open", "Boot and 1 door open", "Boot, bonnet and 2 doors open", with up to two door places listed.
   - The faces swap in place (docs/MOTION.md swap); border and fill cross over 300 ms. Odometer, trip time and average speed are on the Car page only.

**Music card V1** (560 × 672, padding 28; round 3, owner decision 2026-11-22, docs/ROUND3.md sections 5-6; `ui/home/MusicCard.kt`, `MusicCardPicks.kt`, `MusicCardIdle.kt`):
- Background `linear-gradient(165°, c1@33% 0%, c2@12% 42%, rgba(14,14,18,0.92) 72%)`, border 1 px `rgba(255,255,255,0.10)`.
- **No source label** (the old "• Spotify" row is gone).
- Top row: album art 160 × 160, radius 18, soft shadow in c1 (a tap opens the song's app; locked while moving with the "Opens when you're parked" hint, A12); beside it, 24 px away, the title 38/600 (letter-spacing −0.5, one line, ellipsis), the artist 26 sub, and 16 px under the artist the visualiser: 22 bars, 6 px wide, 4 px apart, 30 tall, gradient c2→c1. Energy scales with speed: `energy = 0.45 + 0.55·min(1, v/100)`.
- After a Spotify handoff, "Continued from iPhone" (22 sub) swaps in place of the visualiser for 4 s.
- Progress 20 px below: 4 px track `rgba(255,255,255,0.16)`, fill silver. Display-only on Home (no thumb).
- Transport 20 px below, centred, gap 56: previous (88 hit area, 48 icon), play/pause (92 metal circle, 38 icon `#0B0B0D`), next (88/48). No shuffle or repeat on Home.
- Flexible space, then the chip switcher: "Up next", "Recent", "Playlists". Chips 60 tall, padding 0 22, radius 30, 22 px text, gap 10. Active: white 16 % fill, 1.5 px white-30 % border, 600, white. Inactive: transparent, 1.5 px white-14 % border, sub text. Default: Up next when the queue has items, else Recent; the owner's pick survives page changes.
- Covers 16 px under the chips: 4 covers, 116 px square, radius 14, spread across the width; under each a title 22/600 in at most 2 lines (wrapped at word boundaries, the overflow ellipsized after the last whole word) and a subtitle 22 sub on one line. A gradient placeholder until the cover loads, then a fade; night dims covers to 70 %. Loading shows still placeholder tiles (no spinner); empty shows one short line; a missing scope or sign-in shows "Sign in to Spotify to see this" with a Sign in button (locked while moving: it opens a keyboard).
- What the chips show: Up next = the playing app's queue (a tap skips to it); Recent = Spotify recently played; Playlists = the owner's playlists ("N songs"). A Recent or Playlists tap plays on the car at once (REQUIREMENTS M2). Chips and covers stay live while moving (owner decision 2026-11-21, M3).
- No car-audio hint (removed after car test 2026-11-23): the canbox reports Radio even while the car is on AUX, and the owner wants no alerts. The chips and covers always show.
- **Nothing playing:** "Nothing playing" (32/600) over "Tap a cover to play" (22 sub); the Spotify and YT Music buttons top right (locked while moving); chips Recent (default) and Playlists 14 px under the header; six 136 px covers in a 3 × 2 grid, row gap 12, 16 px under the chips, each with a small play badge and the same 2-line title rule. Bottom padding 24 (two rows of 136 px covers with 2-line titles need it). The background glow turns neutral grey: blobs `#4A4F5A` and `#353943` (`ui/home` `glowColors`, used by UiModule's BlobBackground).

**Waze panel**: card radius 28, padding 0, hosting the live Waze app; screen rect (1032, 24)–(1760, 696), which is exactly what `setPanelBounds` reports. Our only overlays are the expand button (80×80, radius 24, `rgba(10,10,12,0.88)`, top-right inset 24) that opens Waze full screen, and the search button left of it (gap 16). Waze draws its own banner, ETA and controls.

## Media page (rail: Media active)

v4, owner-approved 2026-11-23: mock-ups at the exact screen size in `docs/mocks/media-v4/` (`b.html` now playing, `a.html` a playlist open). Sizes are px. Code: `ui/pages/MediaPage.kt` (sources, Now playing, side card, knob) and `ui/pages/MediaPlaylist.kt` (playlist card, compact player).

Source bar 112 · then either the player card 864 and the side card (to x 1760), or the playlist card 1104 and the compact player 472 · rail.
- **Source bar** (x 24, 112 wide, icons only, 80 px tiles from 32 px down, 20 apart): Spotify, YT Music, car radio (the original Audio 20 screen via `changeMenu main_original`), Bluetooth (stock BT music via `media_bluetoothmusic`), a divider (48 × 1, white 12 %), Library (the side card's Playlists). The active source sits on a white-13 % tile in its brand colour (Spotify #1ED760, YT Music #FF0033, Bluetooth blue) with a 10 px dot while it plays; the tile glides to a new source (snappy). Spotify and YT Music lock while moving unless already playing (dimmed, small lock). Each tile carries its name for accessibility.
- **Now playing** (nothing opened; x 160, 864 wide, the song-tinted card):
  - Art 280 (radius 24) at 40/40; beside it, centred on the art's height: title 60/700 (line 68), artist 30 #B9B9C0, album 22 sub ("Continued from iPhone" takes the album line after a handoff). No source label: the source bar says it. No heart (the mock-up has none).
  - "From <playlist>" chip under them when Spotify plays from a playlist or album (the `GET /me/player` context, for the same song): 52 tall, radius 26, white 8 %, 36 px cover, 20 px text, chevron. A tap opens that playlist.
  - Visualiser at y 352: 56 bars of 8, 52 tall; the bars up to the playback position solid in the song colour (the glow colour), the rest at 35 %.
  - Progress at y 432: 6 px track (white 14 %), seekable when parked on an 80 px strip; times 22 px at y 452 (none for the phone's Bluetooth audio).
  - Transport at y 520, 112 px in from each side: shuffle, previous, play/pause 112, next, repeat (80 px tiles).
- **Side card** (x 1048 to 1760): the next-turn chip at the top while navigating (88 tall; the block below moves down), the Home music card's chips (Up next, Recent, Playlists, same sliding pill), then full rows: 84 tall, art 64 radius 12, title 26/600, subtitle 20 sub, a chevron on playlists. An Up next row skips to the song, a Recent row plays it, a playlist row opens it here. The list scrolls (iOS physics) and fades out over its last 90 px.
- **Playlist open** (`a.html`):
  - Card x 160, 1104 wide. Header at 32/32: cover 192 (radius 20), then the kicker PLAYLIST or ALBUM (18/600, letter spacing 2, sub), title 52/700 (line 60), meta "artists · N songs · 2 h 51 min" (22 sub; the length once every page is in), the Play pill (64 tall, #1ED760, dark 24/700) and a 64 px round shuffle button. "‹ Now playing" chip at the top right (56 tall, white 10 %).
  - Songs from y 252 in two columns of 524 (16 apart, 20 in from the card), column-major in blocks of five rows: 1-5 left, 6-10 right, 11-15 left and 16-20 right below them, and so on; both scroll together (iOS fling and rubber band) and fade out at the bottom. Rows 76 tall, 4 apart: number (22, #7D7D86) or, on the playing song, a green three-bar equaliser following the music; art 56 radius 10; title 26/600, artist 20 sub; length 22 sub. The playing row is tinted green 10 % with its title green.
  - Opens at the top, or one row above the playing song when that song is further down than the first screen. Signed out: the existing "Sign in to Spotify to see this" prompt (locked while moving); offline or not found: one line.
  - Compact player, x 1288, 472 wide: next-turn chip, art 152 with title 34/700 and artist 22, visualiser (30 bars of 9, 48 tall), 6 px progress and 20 px times, transport (72 px tiles, play 96), "Up next" and the next song (art 56; a tap skips to it).
- **Behaviour** (owner, 2026-11-23): only a Playlists cover on the Home music card opens the Media page, with that playlist open (scrolled to the playing song if it is in it); nothing plays until a song or Play is tapped there. Up next and Recent covers still play at once, staying on Home. A song row plays within its playlist or album (Web API `context_uri` + `offset`, through PlayOnCar: never Spotify full screen while moving); Play = from the top with shuffle off; shuffle = shuffle on, from a random song. "‹ Now playing", the Music rail tab and the knob's Back return to Now playing; the "From" chip reopens it. The playlist view is Spotify only; YT Music and Bluetooth keep Now playing as before, and the side card's Up next is the session queue.
- **Knob:** at tab level as everywhere: turn and slide switch the tab, push plays/pauses. With a playlist open the page keeps the knob: a turn walks the songs by number (the ring appears on the playing song, else the first), a push plays the focused song (after a touch the first push only shows the ring), Back closes the playlist with the ring on its row in the side card (turn walks the rows, push opens or plays one); Back again leaves the page level, a third goes Home.
- **Motion:** a Home playlist cover flies into the header (gentle shared element, like the artwork) while the header text and buttons rise 24 px and fade in; the first rows on screen rise 24 px and fade in 30 ms apart (four at most). Back to Now playing fades on the exit token. Source highlight and chips: snappy glide; the playing row's tint, title and equaliser crossfade (smooth). Moving: crossfades only (no flight, no travel, no stagger).

## Car page (rail: Car active)

- **Left card (720 wide, at the left screen padding):**
  - "CLA 180" 30/600.
  - Status lines 24 px: green check "Doors, boot and bonnet closed", or a red list of what is open; amber items for warnings.
  - Large top-down car (172×360) with doors, boot and bonnet highlighted when open.
  - Tyre values only if TPMS is supported.
  - Bottom: one full-width button (84 tall, radius 24, `rgba(255,255,255,0.07)`): **Original screen** (`main_original`). No camera buttons: this car has no accessible cameras (owner decision 2026-11-21, REQUIREMENTS B2).
- **Right column** (up to x 1760, left of the rail):
  - **Trip card:** a 3-column grid of label 22 sub / value 44/600 / unit 20 sub. Range km (only once a nonzero range is reported), Odometer km (grouped digits), Average fuel L/100 km (only if reported), Average speed km/h (or a one-word reason in 30/600 grey, e.g. "Parked"), Outside °C, Trip time h:mm.
  - **Status card:** 3×2 flat, read-only rows (no tile background): icon in a 52 px soft square, label 22 sub, value 28/600. Seatbelt, Handbrake, Lights, ESP, Gear (P/R/D from CAN), Sport.
  - Hide rows the car doesn't report.

## Phone page (rail: Phone active)

Not mocked; keep it consistent and minimal:
- Large "Open phone" (stock BT phone UI via `changeMenu main_phone`).
- Last 6 calls from the BT protocol, if decodable (name or number, time, direction icon). Tapping one opens the stock phone page.
- During a call, this page shows the active call card.

## Apps page (rail: Apps active)

Grid of large tiles (icon 96, label 24, tile ≥ 200×180):
- Waze (full screen), Spotify, YT Music, CarPlay (ZLink; "Starting CarPlay…" while it is unhidden and opened, disabled with a hint if not installed), Google Maps, Mercedes (the car's original screen, car-front line icon), Play Store, then the owner's apps (own icon on a standard plate), then Settings.
- **Settings** (ours): Sound (opens stock EQ via `changeMenu main_setting` for now), Brightness, Screen off (`main_close_screen`), Spotify account (sign in/out), Mercedes system settings (stock), About/diagnostics (data-source health: log reader status, last frame time, Waze host strategy, Visualizer status).
- While moving, tiles that open full-screen app UIs show a lock badge and don't open (Waze full screen is allowed).

## Overlays (Home and every page)

- **Incoming/active call:**
  - A card centred in the part of Home without the map (x 196–836, between the left padding and the Waze panel; top 48, width 640, radius 32, `rgba(24,24,28,0.97)`). The same slot on every page.
  - Avatar 112 metal circle with initials · "Incoming call · Mobile" 22 sub · name 48/700.
  - Buttons 110 tall, radius 28: Decline (`#EF4444`, left) and Answer (`#22C55E`, right).
  - On Home dim only x < 1032 (`rgba(0,0,0,0.5)`); the other pages have no map and dim fully. **Never dim or cover the Waze panel.**
  - The buttons trigger the stock BT service (simulate via the stock key path, or `changeMenu main_phone` if direct control isn't available). Document what's possible.
- **Alerts and the climate card** (owner decision 2026-11-21: "centered on the screen but not in the way of anything important"): one compact pill, 760 × 80, fully rounded, top 16.
  - Centred horizontally in the part of the screen without the map: on Home between the left screen padding and the Waze panel (x 136–896, centred on 24–1008), on every other page across the whole screen (x 580–1340). It ends at y 96, above the Home clock's digits (y 104), and on Home it never reaches the Waze panel (G3).
  - Over another app in front (Waze or CarPlay full screen) the safety pill uses the screen-centred slot, clear of Waze's next-turn card (top left) and ETA bar (bottom).
- **Safety alert while moving** (door/boot/bonnet open, belt off, handbrake on): surface `#3A0D0D`, 3 px red border, red warning icon 44, text 32/700 white ("Rear left door open"), speed 26/600 pink at the right end ("32 km/h"). Stays until resolved. No flashing.
- **Warning** (low tyre, lights left on when parked): surface `rgba(40,28,6,0.96)`, 2 px amber border, amber icon 40, "Title · detail" on one line (30/700 + 24 sub), dismiss ✕ 56 circle inside an 80 × 80 target at the right end. After dismissal, the Home car card stays amber.
- **Route from iPhone**: green 2 px border, navigation icon in a 52 circle, "Route from iPhone · destination" on one line.
- **Climate feedback:** read-only, in the same pill: fan icon + 5 bars, "L 21.5°  R 22°" (36/600; grey when the system is off), then a 24 silver line "AUTO · A/C on · Recirc off". Hides 4 s after the last change.
- **Active call banner:** spans the map-free part of Home (x 24–1008, top 24, height 112), centred like the call card.
- **Volume:** a vertical pill 104 wide, opaque `#18181C`, over the rail at the right edge (the driver's side, B8): x 1788–1892, y 40–680, i.e. centred on the rail and 16 px inside its card, so it hides every rail item while it shows and never touches the Waze map. Value 34/700, a metal fill bar and a speaker icon. Hides 1.5 s after the last change. It takes no touches, so the rail stays usable underneath. (Chosen over the map's right edge because it fits the 112 px rail: G3 then needs no exception at all.)
- **One overlay at a time; queue by priority** (see SPEC §7).

## Motion and lockouts

- **Moving** = speed > 5 km/h.
- While moving: no video, no keyboard, lists ≤ 6 rows, Media seek disabled, Apps tiles locked except Waze. The Home music card's chips and covers stay live (owner decision 2026-11-21, REQUIREMENTS M3).
- Screen transitions: 200 ms fade/slide, no bouncy springs.
