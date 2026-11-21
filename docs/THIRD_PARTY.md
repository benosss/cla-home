# Third-party material bundled in CLA Home

This file lists the third-party files that ship inside the APK as files of their own (not as compiled
libraries), with their licence and where the licence text lives in the APK.

## D-DIN typeface

| | |
| --- | --- |
| What | D-DIN, an open-source revival of DIN 1451 (the German road-sign lettering). Design: Charles Nix (Monotype), commissioned and released by Datto. |
| Copyright | Copyright (c) 2017 Datto Inc. (https://www.datto.com/fonts/d-din), with Reserved Font Names "D-DIN", "D-DIN Condensed" and "D-DIN Expanded". |
| Licence | SIL Open Font License, Version 1.1 |
| Version | 1.0 (2017-10-26, first public release) |
| Source | Fedora package `d-din-fonts-1.0-22.fc45.src.rpm`, which carries Datto's `D-DIN_complete-v1.0.zip` |
| Used for | All text in the UI (docs/DESIGN-v3.md "Type") |

**Files in the APK.** The four fonts are bundled byte for byte as published; only the file names change, because
Android resource names must be lower case with underscores. Renaming a file doesn't modify the Font Software, so
the Reserved Font Names still apply to the fonts unchanged.

| Bundled as | Original file | Weight | SHA-256 |
| --- | --- | --- | --- |
| `app/src/main/res/font/d_din_regular.ttf` | `D-DIN.ttf` | 400 | `705bece88e33c8f86d0ace0c7d93ee143b745cba7a99643753a4f91c3c22e204` |
| `app/src/main/res/font/d_din_bold.ttf` | `D-DIN-Bold.ttf` | 700 | `69cc46d24509802693a2a5f6e1b18bcad65f8baf5fd3c08b9bd364beb2a8bdd5` |
| `app/src/main/res/font/d_din_condensed_regular.ttf` | `D-DINCondensed.ttf` | 400 | `724b48d534dbcde7a9f039bddc3a7344d4913de43726f3b7d7a56f0770a8ea6b` |
| `app/src/main/res/font/d_din_condensed_bold.ttf` | `D-DINCondensed-Bold.ttf` | 700 | `664e694799db84a910f08edc717916763a2e3f23ee44b4530769968768b34293` |

`FontAssetsTest` (app/src/test/java/app/clahome/ui/) checks these hashes, so a changed or re-encoded font fails the
build's tests.

**Licence text in the APK.** The OFL requires the copyright notice and the licence to travel with the fonts:

- `app/src/main/assets/licenses/D-DIN-OFL-1.1.txt`: the licence, with Datto's copyright and reserved names;
- `app/src/main/assets/licenses/D-DIN-FONTLOG.txt`: the family's FONTLOG, which the authors ask to be
  distributed with the fonts.

**What the OFL allows here.** Bundling the fonts in an app, including a privately installed one, is allowed as long
as the fonts are not sold on their own and the licence and copyright notice go with them. The fonts are not
modified. If they ever are (subsetting, hinting changes, added glyphs), the result must not use the reserved
names, must stay under the OFL, and this file must say so.

**Coverage worth knowing.** Basic Latin, Latin-1 Supplement and the rest of ISO 8859-15 (so `°`, `—`, `…` and
curly quotes are present). There is no `→` and no `tnum` (tabular figures) feature, and the digits are proportional.
The UI therefore gives digits fixed widths in code (`tabularFigures` in `ui/theme/Tokens.kt`) instead of relying on
an OpenType feature.
