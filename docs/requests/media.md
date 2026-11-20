# Requests from the media area (audit round, branch `audit/media`)

## UI: glow opacity must use the A3 cap (35 %)

- **Status:** done (audit/ui + merge): the UI rescaled DESIGN's curve to the 35 % cap; at the merge `BlobMotion` delegates to `MediaMotion.glowAlpha` / `phaseRatePerSec` / `amplitude`, so there is one formula. **Superseded (2026-11-21):** the owner raised the cap to 39 % (A3), and the glow now has its own colours (`MediaColors.glow1/glow2`); see docs/REVIEW.md #18-19.
- **What:** in `ui/components/BlobBackground.kt`, replace `BlobMotion.glow()` (`min(0.6, 0.42 + v/700)`, night 0.15) with `app.clahome.core.MediaMotion.glowAlpha(speedKmh, night)`. Keep the x0.75 / x0.45 weights for blobs 2 and 3. Optionally use `MediaMotion.phaseRatePerSec(v)` and `MediaMotion.amplitude(v)` for the drift too.
- **Why:** REQUIREMENTS A3 says "Glow is at most 35 % opacity". The current curve reaches 0.42–0.60 in the day. `MediaMotion.glowAlpha` keeps DESIGN's speed curve but rescales it into the cap: 0.245 when parked, rising to 0.35 from 126 km/h, and 0.15 at night. It's unit-tested in `ArtColorsAndBandsTest`. `ArtColors` also clamps song colours against this 35 % worst case, so the tint behind text stays at luminance ≤ 0.06.
- **Workaround until then:** none needed for safety. The colours are already clamped for a 35 % glow. A higher glow only makes the background brighter than the owner asked for.

## UI: visualiser energy from the shared formula

- **Status:** done (merge): `visualizerEnergy()` in `ui/components/Components.kt` delegates to `MediaMotion.visualizerEnergy`.
- **What:** in `ui/home/HomePage.kt:321` and `ui/pages/MediaPage.kt:204`, replace the inline `0.45f + 0.55f * min(1f, v / 100f)` with `MediaMotion.visualizerEnergy(v.toFloat())`.
- **Why:** this keeps the D3/A4 formula in one tested place. The inline formula is currently identical, so nothing changes visually.

## UI: Bluetooth audio as a Media source

- **Status:** done (merge): `isBluetoothSource` accepts `Packages.BT_AUDIO`, so the Bluetooth source row is active; for BT the Media page shows no times and no seek thumb (screenshot `media_bluetooth.png`). The optional Bluetooth-blue dot was not added: A2 keeps colour for status and the app's own brand dot only.
- **What:**
  1. On the Media page, the "Bluetooth" source row should be `active` when `media?.appPackage == Packages.BT_AUDIO`. Its subtitle should say "Playing" or "Paused" like the other rows.
  2. For `appPackage == Packages.BT_AUDIO`, `durationMs` is 0 because the BT module doesn't report a position. On Home and Media, show no progress times or "Live" label for this source. An empty 4 px track is fine.
  3. Optional: `appColor(Packages.BT_AUDIO)` could use a Bluetooth blue. It falls back to neutral today.
- **Why:** REQUIREMENTS B10/D5. Bluetooth audio from the phone (for example YT Music on the iPhone) now shows on the music card with its title and artist (`media/bt/`). Transport goes to the stock BT service. `media.openApp(Packages.BT_AUDIO)` opens the stock BT music screen.
- **Workaround until then:** the card shows the BT track with the label "Bluetooth", but the source row isn't highlighted and the time label reads "Live".

## UI: "This car in Spotify Connect" picker on the Spotify account page

- **Status:** done (merge): a "This car in Spotify Connect" card on the Spotify account page (parked and signed in only): Automatic plus up to 5 devices, pin on tap, Refresh, knob-focusable. `UiInteractionTest.spotifyConnectPickerPinsTheCarWhenParked`, screenshot `spotify_account.png`.
- **What:** on `Page.SPOTIFY_SIGN_IN`, while signed in and parked, add a list:
  - It comes from `graph.spotify.connectDevices()` (suspend, safe on main) and shows name, type, a "This car" badge for `isThisUnit` and a check for `isPinned`.
  - Tapping a row calls `graph.spotify.pinDevice(id)`. An "Automatic" row calls `graph.spotify.pinDevice(null)`.
  - Add a "Refresh" action that re-calls `connectDevices()`. Cap the list at 6 rows (A12).
- **Why:** REQUIREMENTS D4 and SPEC section 5 ("make the match configurable"). Automatic matching uses, in order:
  - the remembered id;
  - the unit's system device name, `Build.MODEL` or Bluetooth name;
  - an optional hint;
  - the single device that appears after Spotify is started here.

  If Spotify on the unit names itself unexpectedly, pinning once at sign-in (DEVICE-STAGE K5) makes the handoff exact.
- **Workaround until then:** automatic matching. A wrong weak guess is never remembered: it's learned only after the car's own Spotify session starts playing.

## UI: handoff status wording for the new reasons

- **Status:** done (merge): `reasonText()` in `ui/pages/SettingsPage.kt` ("car on", "screen on", ...).
- **What:** `AppsPage.kt:178` prints `reason.name.lowercase()`. The new values `CAR_WAKE` and `SCREEN_ON` would read "car_wake" / "screen_on". Map them to "car on" / "screen on".

## Car: share the BT analyzer lines instead of a second logcat process

- **Status:** declined (merge): the dedicated BT follower is tag-filtered by logd and idle without BT traffic, so J3 holds; sharing the pipeline's lines needs a new core contract plus replay of the seed so a late subscriber knows the current track. Revisit if the second process ever shows up in `top`. The LogcatReader note is fixed: its process is now destroyed by a sibling coroutine as soon as the reader is cancelled.
- **What:** expose the BT analyzer messages the pipeline already reads (tag `com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2`), for example `CarLogPipeline.btLines: SharedFlow<String>` (raw lines, live and seeded). Then build `BtAudioSource(graph, lines = { btLines })` in `MediaSessionRepository`.
- **Why:** J3. Until then, `BtAudioSource` runs its own tag-filtered `logcat -T 1000 -s <BT tag>:D` follower. It's cheap (BT traffic only, idle otherwise) but it's a second process.
- **Note for the car agent:** `LogcatReader.readProcess` destroys the process in `Job.invokeOnCompletion`. That only fires after the blocking `readLine()` returns, so a cancelled reader lingers until the next log line. `BtAudioSource.readProcess` uses a sibling coroutine that destroys the process the moment the scope is cancelled.

## System: things media relies on (no change needed if kept)

- **Status:** info, checked at the merge: the listener class name, `MediaSessionRepository.NOTIFICATION_LISTENER` and `deploy/common.sh` agree; RECORD_AUDIO is in `install.sh`'s grant list.
- `app.clahome.system.WazeNotificationListener` is the fallback component for `MediaSessionManager.getActiveSessions` if MEDIA_CONTENT_CONTROL is ever refused. If it's renamed, update `MediaSessionRepository.NOTIFICATION_LISTENER`. `deploy/install.sh` grants its notification access already.
- `RECORD_AUDIO` must stay in the `pm grant` list of `install.sh` (Visualizer on session 0). Without it, the visualiser falls back to the synthetic pattern and logs it once.
- CarCoreService's handoff triggers (BOOT/NETWORK_UP, IPHONE_USB, IPHONE_BLUETOOTH) stay as they are. The media area adds CAR_WAKE (MCU wake or standby end) and SCREEN_ON itself, in `media/spotify/HandoffTriggers.kt`. Duplicate triggers are collapsed by `HandoffScheduler`.
- PERMISSIONS.md: no new permissions. Bluetooth transport is an explicit broadcast to the stock launcher's exported `MusicControlReceiver` (MEDIA_BUTTON with a KeyEvent extra), and screen-on uses a runtime receiver for a protected broadcast.

## Merger: shared files changed additively

- **Status:** done (merge): CONTRACTS.md section 4 documents them.
- `core/Media.kt`:
  - `HandoffReason.CAR_WAKE` and `HandoffReason.SCREEN_ON`.
  - `data class ConnectDevice`.
  - Default methods `SpotifyHandoff.connectDevices()` (suspend, returns an empty list) and `SpotifyHandoff.pinDevice(id)` (no-op). Fakes need no change.
- `core/Stock.kt`: `Packages.BT_AUDIO` (pseudo package for Bluetooth audio).
- `core/MediaMotion.kt` (new): the glow, energy, phase and amplitude formulas, plus the worst-case tint coverage used by `ArtColors`.
- CONTRACTS.md section 4 should mention `Packages.BT_AUDIO`, `ConnectDevice` and the picker methods, and that `MediaRepository` also covers Bluetooth audio from the stock module.
