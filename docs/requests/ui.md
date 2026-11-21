# UI requests (audit/ui)

## SendToCarRelay behaviour the Settings page relies on

- **Status:** checked at the merge: `publishUrl()` only formats a string and is null without a valid topic; `lastRoute.receivedAtMs` uses `graph.env.clock`; `lastError` is a fixed text, `HTTP <code>` or an exception class name, never the topic.
- **What:** in the real `SendToCarRelay` (system/), keep these properties, which the UI depends on:
  - `publishUrl()` is cheap and main-thread safe (the UI calls it once per relay state change) and returns `null` whenever the feature is disabled (no topic).
  - `lastRoute.value.receivedAtMs` uses `graph.env.clock` (elapsedRealtime base). The UI shows "Route from iPhone" for 4 s after it and never for a route that is older when the UI starts.
  - `status.lastError` never contains the topic or the URL. The UI also redacts the URL and its last path segment before showing it (`redactTopic`), but that is only a backstop.
- **Why:** REQUIREMENTS C6 and I1. The QR code is drawn only after "Show setup code", only when parked, for at most 60 s, and the URL is never rendered as text.

## Send to CLA: the DISABLED wording and the setup-code report (car-test kit, 2026-11-21)

- **Status:** open (requested by `feat/car-test-kit`; the UI files belong to the UI agent).
- **What:**
  1. `ui/pages/SettingsPage.kt` `relayText(RelayState.DISABLED)` still says "Not set up in this build". The topic is no
     longer in the build: it is provisioned on the unit. Say "Not set up: run deploy/provision-ntfy.sh" (or show the
     relay's fixed, non-secret `lastError` reason), matching docs/STATUS.md and docs/SEND-TO-CAR.md.
  2. Report the setup QR's visibility to the service dump: call
     `app.clahome.system.diag.SetupCodeReport.report(ui.setupCodeRevealed)` whenever `UiState.setupCodeRevealed`
     changes (for example a `LaunchedEffect(ui.setupCodeRevealed)` next to `SetupCodeTimeout` in `ui/UiModule.kt`).
     A flag only, never the code or the URL.
- **Why:** C6/I1. `deploy/collect.sh --screenshot` refuses unless the dump says `setupCode: hidden`. Without the report,
  the dump can only say `possible` whenever Settings is in front with a topic provisioned, so screenshots of Settings
  are always refused (fail safe). With it, the dump says `revealed` or `hidden` exactly.

## Radar levels in CarState

- **Status:** checked at the merge: the decoder keeps the stock units (level = ceil(raw/15), idle 12, `iHide()` at >= 7); null until a radar frame.
- **What:** keep `CarState.radar` in the stock driver's units: 0 = closest, 7 or more = nothing there (`CarRadarInfo.iHide`), idle 12. Use `null` until a 0x04/0x05 frame is seen.
- **Why:** the Car page draws the parking-sensor arcs (B16) with these thresholds: 0–2 red, 3–4 amber, 5–6 green, 7+ hidden.

## Bluetooth audio session package

- **Status:** resolved at the merge: BT audio from the stock module is `Packages.BT_AUDIO` (media); `isBluetoothSource` accepts it.
- **What:** confirm `MediaState.appPackage` for Bluetooth music from the phone on this unit. The UI marks the Media page's Bluetooth source as active when it is `com.touchus.benchilauncher`, `com.android.bluetooth`, or any package containing "bluetooth" (`isBluetoothSource`). Tell us if the unit uses something else.
- **Why:** B10 (Bluetooth music shows as a Media source).

## STATUS.md and PERFORMANCE.md, UI sections

- **Status:** done (merge): docs/STATUS.md and docs/PERFORMANCE.md rewritten.
- **What:** replace the UI claims in `docs/STATUS.md` and `docs/PERFORMANCE.md` with the audit/ui result:
  - The Waze panel draws nothing off Home and re-sends its bounds when Home returns.
  - Glow is capped at 35 % (A3). DESIGN's curve is rescaled, not clipped.
  - The blob background, visualiser and progress bar each sit in their own graphics layer, so per-frame redraws don't re-record the rest of the screen. `RecompositionTest` proves no Root or page recomposition while animating.
  - There are 32 UI screenshots.
  - The Apps list is dynamic.
  - The Car page has radar and climate.
  - Long-pressing Home turns the screen off.
  - Back and Home close the 360 camera view opened from the Car page.
  - The Send to CLA card is new.
- **Why:** both docs are out of date for the UI.

## Owner questions (no code change needed now)

- **Status:** 2 and 3 answered by the owner on 2026-11-21 (REQUIREMENTS A12/B12 and B8/G3) and applied at the merge: CarPlay opens while moving (`UiInteractionTest.carPlayOpensWhileMovingLikeWaze`), and the volume pill may overlap the map's right edge. 1 stays open until the owner compares the curves in the car (REQUIREMENTS A3); it is listed in docs/STATUS.md "Owner questions".
- **What:**
  1. **Glow (answered 2026-11-21: 39 % cap, applied):** REQUIREMENTS A3 caps the glow at 35 %, while DESIGN's formula runs 0.42–0.60. The UI keeps DESIGN's speed curve and scales it so it peaks at 0.35 (0.245 parked). Is that the intended reading?
  2. **CarPlay while moving:** DESIGN locks every full-screen app tile except Waze, so CarPlay (ZLink) is locked while moving too. CarPlay is itself a driving UI. Should it be allowed like Waze?
  3. **Volume pill:** B8 puts it at the driver's-side right edge, which overlaps the Waze panel for 1.5 s. G3 says nothing covers the map. The UI follows B8. Confirm.
- **Why:** these are owner decisions; the UI follows the written baseline meanwhile.
