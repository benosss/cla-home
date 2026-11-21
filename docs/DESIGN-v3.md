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
