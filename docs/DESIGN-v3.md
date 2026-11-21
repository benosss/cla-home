# Design refinement v3: typography and restraint

**Status:** a proposal. Build it on a branch and show before/after screenshots. It merges only after the owner signs off.

**Source:** the owner's design doc, tab "Refinement (v3)" (https://claude.ai/artifact/4CbqYRw7Zvb33VuV6YDjBz). It was written with Anthropic's frontend-design skill (`~/.claude/skills/frontend-design/SKILL.md`).

**Precedence:** where this file and docs/REQUIREMENTS.md disagree, REQUIREMENTS wins. Owner decisions are never changed:
- dark Style D, near-black panels, the fixed white/metallic-grey accent;
- song colour only on the music card and the drifting glow (39% peak);
- the left icon rail with 5 items, then the info column, the music card, and live Waze on the right;
- text at least 22 px, targets at least 80 px;
- the overlay and priority rules, and the lockouts.

## Subject

- **Car and context:** the screen is in a Mercedes CLA 180 (W117) with right-hand drive. The driver glances from about 75 cm for under a second; passengers watch the glow.
- **Job:** keep music and navigation one glance or one press away, and show the car status the cluster hides.
- **Visual vernacular:**
  - piano-black trim;
  - satin-silver rings on the turbine vents and the console knob;
  - white-on-black dials;
  - DIN road-sign lettering.

## What reads as a default today, and the change

| Default | Where | Change |
| --- | --- | --- |
| The system font (Roboto), with 9 ad-hoc sizes from 20 to 88 px | Every screen | One D-DIN family on a 5-size scale |
| Every block in its own rounded card, with radii of 18, 20, 24, 28 and 32 | Home, Car, Media | Boxes only for things that act together. Panels 28 px, controls inside panels 20 px, full pill only for status chips. |
| A box around the clock and weather | Home, top left | The clock and weather sit directly on the background, on the drifting glow |
| Middle-dot strings ("A · B") | Status line "SIM 4G · iPhone"; call overlay "Incoming call · Mobile", "Calling · Mobile", "On call · 1:35"; climate "21° · 22°"; the climate overlay's joinToString(" · ") | Separate items, each with its own icon, line or spacing. Comments and formulas in code are fine. |
| Metal on 3+ things at once | Active rail item, play, heart (Media) and any other metal fills | Metal only on the play button and the active rail item. The heart becomes an outline icon button. |
| Labels nobody needs | "Sources" above the Media source list | Removed, since the list explains itself. Keep labels that carry information ("Up next", "Camera views"). |
| System words | "Audio 20 screen", and "Open" under YT Music | "Opens the car's radio" and "Not playing". Bluetooth: "Audio from your phone". Review all UI copy (see Words). |

## Tokens

**Colour:** no new colours; only where the metal appears changes.

| Name | Hex | Used for |
| --- | --- | --- |
| Piano black | #060608 | Background |
| Console | #111115 at 86% | The panels that remain |
| Satin silver | #E6E8EB | Icons and bright text |
| Brushed aluminium | #F5F6F8 → #AEB3BB | The play button and the active rail item only |
| Graphite | #A1A1A6 | Units, captions, secondary text |
| Status | #34D399, #F59E0B, #EF4444 (critical surface #3A0D0D) | Car status only |

The night variants already in `Tokens.kt` stay (whites #E0E0E0 and the dimmed metal).

**Type:** one family, D-DIN, an open-source revival of DIN 1451 (Datto, SIL OFL 1.1).
- Files are staged at `/Users/bhavish/.t3/scratch/2026-11-20-okay-i-have-this-mercedes-acb05a73/staging/fonts/`: D-DIN.ttf, D-DIN-Bold.ttf, D-DINCondensed.ttf, D-DINCondensed-Bold.ttf, plus OFL-1.1.txt, FONTLOG.txt, SHA256SUMS and SOURCE.txt (from Fedora's d-din-fonts package).
- Bundle them unmodified under `app/src/main/res/font/` with Android-legal names: `d_din_regular.ttf`, `d_din_bold.ttf`, `d_din_condensed_regular.ttf`, `d_din_condensed_bold.ttf`.
- Ship the licence too, for example `app/src/main/assets/licenses/D-DIN-OFL-1.1.txt`, and record it in `docs/THIRD_PARTY.md`.
- Use fixed-width figures for anything that changes: the clock, timers, speeds, distances, trip values. Use `fontFeatureSettings = "tnum"` if the font supports it; otherwise check visually that the digits don't jump.
- Weights: Regular (400) and Bold (700) only. Nothing below 400, because thin text blurs on black at night.

Scale: the classic Elements of Typographic Style steps 16/18/24/36/60 pt, × 1.5 for this screen's px.

| Role | Size | Face |
| --- | --- | --- |
| Clock (Home) | 90 px | D-DIN Condensed Bold, fixed-width figures |
| Big values: track title on Media, distance on the next-turn chip, the big trip numbers on the Car page | 54 px | D-DIN Bold |
| Titles and values: song title on Home, car stats, overlay titles, page titles | 36 px | D-DIN Bold |
| Body and labels: list rows, buttons, status rows | 27 px | D-DIN Regular (Bold for emphasis) |
| Secondary: units, artist, captions, hints | 24 px | D-DIN Regular, Graphite |

The rail clock (non-Home pages) uses 27 px Condensed Bold. Map every existing size onto this scale. Where something no longer fits (ellipsis on long titles, two columns in the 400 px info column), fix the layout rather than leaving the scale. Nothing may go below 22 px.

## Layout

Home keeps the same columns; only the clock and weather lose their box.

```text
Today
+--+ +---------+ +----------+ +--------+
|  | | 15:42   | |  music   | |        |
|  | | sun 26  | |  card    | |  Waze  |
|  | +---------+ |          | |        |
|  | +---------+ |          | |        |
|  | | car     | |          | |        |
+--+ +---------+ +----------+ +--------+

Refined
+--+  15:42      +----------+ +--------+
|  |  Sat 21 Nov |  music   | |        |
|  |  sun 26     |  card,   | |  Waze  |
|  | +---------+ |  the one | |        |
|  | | car     | |  bold    | |        |
|  | |         | |  thing   | |        |
+--+ +---------+ +----------+ +--------+
```

- Text is left aligned everywhere.
- The status line (connection and phone) becomes separate icon + label items, with no middle dot.
- The car card keeps its box, because it turns red or amber as one unit.
- The rail stays a panel strip.
- Other pages apply the same rules: radius tokens, the type scale, metal only on primary actions, no unneeded boxes or labels. No layout redesign beyond that.

## Principles

1. The music card is the one bold thing: song colour, glow and the metal play button. Everything else stays satin and quiet.
2. Read like the instrument cluster: bright DIN numbers with small grey units, baseline-aligned.
3. Metal means press here.
4. A box only for things that belong together. Information that is just text sits on the black.
5. Words say what happens, in plain language.

**The one risk:** the clock sits large, in DIN Condensed, directly on the drifting glow.

## Words

- Sentence case everywhere. No all-caps labels, no letter-spaced eyebrows, no "→" in button text.
- Use the user's language, not system names.
- Use active verbs that say what happens. For example: "Open phone", "Sign in to Spotify", "Open the car's radio screen".
- An action keeps the same name through its flow.
- Errors and empty states say what's wrong and what to do, without apologising. For example: "Waze isn't installed. Install it from Apps."

## Quality floor and critique

- Every page and overlay, by day and by night, moving and parked, must look right at 1920×720.
- The knob focus ring must stay clearly visible with the new radii.
- Hit targets must stay at least 80 px.
- Re-record all Roborazzi goldens and look at every one. Remove one accessory before calling it done.

## Implementation notes (branch `design/v3`)

Built as specified. Layout geometry, colours, the glow, the rail, the overlay rules and the lockouts are unchanged.
The notes below cover decisions the plan left open and what was found while building.

**Fonts.** The four D-DIN TTFs are bundled byte for byte under `app/src/main/res/font/` with the names above. The
OFL text and the FONTLOG are in `app/src/main/assets/licenses/`, and `docs/THIRD_PARTY.md` records the source and
the hashes. `FontAssetsTest` fails if a file changes. Plain `res/font` needed no build change. In the debug APK they
add about 106 KB compressed (about 200 KB raw), plus 3 KB for the licence files.

**Fixed-width figures.** D-DIN has **no `tnum` feature** and its digits are proportional: a "1" is two thirds as
wide as a "0", and "15:42" is about 32 px wider than "11:11" at 90 px. So the UI does it in code.
`tabularFigures()` in `ui/theme/Tokens.kt` gives each digit letter spacing up to the widest digit of its face,
split before and after the glyph so each digit sits centred, and turns kerning off for the string. The digit widths
are a table (`DinDigits`) that `FontAssetsTest` re-reads from the bundled TTFs. `RenderedTextRulesTest` measures
real layouts: "11:11", "00:00", "20:08" and the others come out within 2 px of each other at 90 px. The colon
never moves. `Figures(...)` is used for the Home and rail clocks, call and track timers, the next-turn distance,
car and trip values, climate temperatures, the volume level, recent-call times and SIM data.

**Type roles.** `TextRole` has CLOCK 90, BIG 54, TITLE 36, BODY 27 and SECONDARY 24, plus RAIL_CLOCK (27,
Condensed Bold). `textStyle(role, …)` is the only place a `TextStyle` is built, and only as Regular or Bold. The
old `text(size)` and `sub(size)` helpers are gone. Old sizes were mapped like this:

| Old (px) | Role |
| --- | --- |
| 88 | CLOCK |
| 64, 52, 48 | BIG (climate temperatures, Media title, the caller on the call card) |
| 46, 44, 40, 36, 34, 30, 28 | TITLE, or BIG for the trip numbers and the next-turn distance |
| 26, 24 (labels, buttons, rows) | BODY |
| 26, 24, 22, 20 (sub) | SECONDARY |

A few roles were picked case by case:
- The car card header "CLA 180" is body bold, not title, so the status pill fits beside it in 400 px.
- Diagnostics values use the secondary size, so the About card holds all its lines.
- Call button labels are body bold.

**Radii.** `Radius.PANEL` 28, `Radius.CONTROL` 20 and `Radius.PILL` (status chip only).
- Changed to 20: rail items (were 26), album art (20/24), the call buttons and their focus rings (28), the Waze
  expand button (24), Car and Settings buttons (24), the next-turn chip (24), queue thumbnails (12), lock badges (18).
- Changed to 28: the call card (was 32) and the volume overlay (was a 52 px pill).
- The transport row's buttons stay circles: the play button is a circle by design, and prev/next/shuffle/repeat
  have no surface, only their focus ring.
- Thin bars (progress, volume level, fan steps, signal bars) keep their own small rounding.

The focus ring keeps its 4 px stroke, 6 px outside the element, with radius element + 6 (26 on controls, 34 on
panels). It stays clearly visible: see `car_focus.png`, `apps_moving.png` and `phone_incoming_focus.png`.

**Metal.** Only `MetalCircle` (play/pause) and `RailItem` (the active page) draw `Ink.metal`, and
`UiSourceRulesTest` enforces it. These lost their metal:
- the Media source tile: the playing source's row now gets the selected surface, rgba(255,255,255,0.16);
- the heart: now an outline icon button, 2 px rgba(255,255,255,0.24) ring, filled white heart when liked;
- shuffle and repeat when on: now the selected surface;
- the call avatars: now a neutral disc with initials;
- the volume fill: now silver;
- Phone "Open phone", "Show setup code", the Spotify account's first button and the chosen Waze strategy: now plain
  controls. The chosen strategy is a `SegmentButton` with the selected surface and a bold white label.

**Boxes and labels removed.**
- The clock and weather have no card. Their text is inset 32 px, so it lines up with the car card's text and the
  status line sits level with the music card's source line. The divider went with the card.
- The "Sources" heading is gone.
- The Car status card's 52 px icon tiles are gone (flat rows, A10). So are the Settings rows' icon tiles and the
  box around "Show setup code".
- On Media, queue thumbnails show only when the app shares artwork. A column of empty squares said nothing.

**Middle dots.** All gone from strings: the status line, call status ("On call" and its timer are now two items),
the climate overlay (one setting per line), `climateValue` ("21.5° / 22°"), diagnostics (commas), the relay detail
(two lines), the Connect picker, the Waze tile and the TPMS line. `UiSourceRulesTest` scans every string literal in
`ui/` and `RenderedTextRulesTest` scans every drawn text. Both fail on "·".

**Words.**

| Where | Was | Now |
| --- | --- | --- |
| Car radio source | "Audio 20 screen" | "Opens the car's radio" |
| Idle Spotify / YT Music source | "Open" | "Not playing" |
| Idle Bluetooth source | "Phone audio" | "Audio from your phone" |
| Settings row subtitles | named where they live in the system | "Bass, treble, balance and fader", "Screen brightness", "The car's original settings", and the Spotify row says what signing in does |
| Spotify account buttons | "Sign in", "Continue from phone now" | "Sign in to Spotify", "Continue from iPhone now" |
| Relay disabled | "Not set up in this build", "Add the ntfy topic file and rebuild…" | "Not set up", "To turn it on, save the ntfy topic on the Mac and run deploy/install.sh" (matches docs/SEND-TO-CAR.md and C6) |
| Climate overlay | "AUTO", "Recirc" | "Auto", "Recirculation" |
| Empty states | | Say what to do, e.g. "Choose a source on the left", "Spotify doesn't share its queue" |

**Fits at 1920×720.** Two new goldens check long text: `home_long_text` and `media_long_text`.
- Long titles, artists, phone names, weather labels and streets end in an ellipsis inside their column.
- The car card's stat columns are sized for "1024 km" and "108 km/h".
- On Media, a two-line title drops the album line so the heart keeps its room.

**Tests added.**
- `RenderedTextRulesTest` renders every page and overlay (parked, moving, night, empty, stale, doors open, on a
  call). It fails if any drawn text is below 22 px, is not Regular or Bold, is not D-DIN, is off the five-step
  scale, or contains a middle dot. It also checks the fixed-width figures.
- `UiSourceRulesTest` checks the sources: no middle-dot strings, no raw sizes, weights or families outside
  Tokens.kt, metal in the two allowed places only, radii only from the tokens, no all-caps words, no "→".
- `FontAssetsTest` checks the font hashes, the licence and the digit table.
