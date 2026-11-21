# Requests from the system area (audit/system)

Everything below is outside `system/`, `deploy/`, the manifest and the build files, so the merger applies it.
The system side of each item is implemented and tested on `audit/system`.

## UI: Send to CLA in Settings (C6)

- **Status:** done (audit/ui): Settings "Send to CLA" card (status, last route, QR only after "Show setup code", parked, 60 s). The double feedback is resolved at the merge: `NtfySendToCarRelay` shows its toast only while Home is not in front; with Home in front the UI banner shows.
- **What:** in Apps → Settings add a "Send to CLA" row/panel that shows:
  - the QR code of `graph.sendToCar.publishUrl()` (zxing is already a dependency), only when it is non-null;
    when null show "Not set up" (no topic provisioned on the unit: `deploy/provision-ntfy.sh`);
  - the status from `graph.sendToCar.status` (`RelayState`: LISTENING "Listening", CONNECTING "Connecting",
    OFFLINE "Offline" (+ `lastError` if any), PAUSED "Paused", DISABLED "Not set up");
  - a one-line hint: "Scan with the iPhone camera, then follow docs/SEND-TO-CAR.md".
- **Secret:** the URL contains the secret topic. Never render it as text, never log it, never use the real
  graph in screenshot tests (FakeServices already returns `https://ntfy.sh/example-topic-for-screenshots`).
- **"Route from iPhone":** the system relay already shows a short toast over the music column (bottom-left,
  never over the Waze panel) on every page and over full-screen Waze. If the UI prefers an in-app banner from
  `graph.sendToCar.lastRoute` (label + `receivedAtMs`, show for ~4 s), tell the merger to remove the
  `showFeedback()` call in `system/sendtocar/NtfySendToCarRelay.kt` so it doesn't show twice.
- **Why:** REQUIREMENTS C6 "Owner setup: Settings shows a QR code of the publish URL".

## UI: stock screens must come to the front (B9, B10/D6, B13, B15)

- **Status:** declined (merge): one path, not both. The car area's `StockLauncherImpl` already primes the stock Launcher, guards the injected HOME (G4) and brings the stock screen to the front, so the UI keeps calling `graph.stockLauncher`. `SystemControlsImpl.openStockScreen` now only adds its own fronting when the stock launcher is not the car's (no `StockHooks`), so nothing is fronted twice.
- **What:** call `graph.systemControls` instead of `graph.stockLauncher` for stock pages that have their own UI:
  - Settings → **Sound** → `graph.systemControls.openSoundSettings()`
  - Settings → **Brightness** and **Mercedes system settings** → `graph.systemControls.openStockScreen(StockMenu.SETTINGS)`
  - Phone → **Open phone** (and tapping a recent call) → `graph.systemControls.openStockScreen(StockMenu.PHONE)`
  - Media → **Bluetooth** source → `graph.systemControls.openStockScreen(StockMenu.BT_MUSIC)`
  - Commands without stock UI (`main_original`/radio, 360 cameras) can stay on `graph.stockLauncher`.
- **Why:** found in the decompiled stock firmware: `ChangeMenuReceiver` → `MainService` VOICE_WAKEUP_MENU (1036)
  first injects KEYCODE_HOME (`UtilTools.sendKeyeventToSystem(3)`) and 200 ms later opens the page inside the
  stock `Launcher` activity (`Launcher.goToIcon`). With CLA Home as default HOME, that HOME key brings OUR screen
  to the front, so the stock page opens invisibly behind it. `SystemControlsImpl.openStockScreen` sends the
  command and then brings the stock `Launcher` (singleTask, exported) to the front after 650 ms.
  (`main_close_screen`, `open360` etc. are handled directly in the receiver and are not affected.)

## UI: screen off (B14)

- **Status:** declined (merge), same reason: the car's StockLauncher tracks the screen-off and wakes it on car keys, calls, safety alerts, ACC on and (merge) a touch. `SystemControlsImpl.screenOff` keeps its key-wake safety net only without `StockHooks`.
- **What:** long-press on the rail's Home item → `graph.systemControls.screenOff()`; the Settings "Screen off"
  row → the same call (instead of `stock::closeScreen`).
- **Why:** REQUIREMENTS B14. `screenOff()` sends `main_close_screen` and also wakes the screen on the next wheel
  or knob input (the stock touch driver wakes it on a touch, but `main_close_screen` via the receiver doesn't
  arm the stock key-wake path).

## UI: CarPlay tile (B12)

- **Status:** done (merge): the CarPlay tile uses `systemControls.isCarPlayAvailable()` / `openCarPlay()`; `UiInteractionTest.carPlayOpensOnlyThroughSystemControls`.
- **What:** Apps → CarPlay tile: `available = graph.systemControls.isCarPlayAvailable()`, `onClick =
  { graph.systemControls.openCarPlay() }` (instead of `launch(context, Packages.ZLINK)`).
- **Why:** B12 "opens only when tapped". `openCarPlay()` records the tap; if ZLink brings itself up within 60 s of
  a phone connecting without a tap, `SystemControlsImpl` sends it back behind our HOME. Without the tap record,
  a deliberate tap right after connecting would be undone.

## UI: SIM data usage in Settings (H9)

- **Status:** done (merge): "SIM data this month" in About and diagnostics with amber/red levels, a bar against the allowance and an allowance button (no limit, 5, 10, 20, 50 GB). Collected only while Settings is shown. Screenshots `settings.png`, `settings_data_exceeded.png`.
- **What:** in Settings show `graph.dataUsage.state` (collect it only while Settings is visible; it polls every
  5 min while collected): "SIM data this month: 3.2 GB" (`usedBytes`, since `periodStartWallMs`), and when
  `limitBytes` is set "of 10 GB" plus warning styling (amber `#F59E0B` when `warning`, red when `exceeded`).
  `state == null` → "Data usage unavailable". Offer a simple allowance picker (e.g. Off / 5 / 10 / 20 / 50 GB)
  that calls `graph.dataUsage.setMonthlyLimit(bytes or null)`.
- **Screenshots:** `AppServices.dataUsage` defaults to `DataUsageProvider.Unavailable`; for a screenshot with
  data, override `dataUsage` in FakeServices with a fixed `DataUsage`.

## Car: `StockLauncher.changeMenu` and the HOME key (B9, B15)

- **Status:** done (merge): the car's path is the one used; see above. `main_instrument` was added to the car's stock-screen set.
- **What:** either route UI-bearing menus (`SETTINGS`, `PHONE`, `BT_MUSIC`, `INSTRUMENT`) through
  `graph.systemControls.openStockScreen(...)` from the UI (request above), or adopt the same "bring the stock
  `Launcher` to the front ~650 ms after the broadcast" step inside `StockLauncherImpl.changeMenu`. Not both.
- **Why:** see "stock screens must come to the front" above.

## Integrator: CONTRACTS.md

- **Status:** done (merge).
- **What:** add rows for the two new additive contracts in `core/`:
  - `SystemControls { openStockScreen(menu); openSoundSettings(); screenOff(); isCarPlayAvailable(); openCarPlay() }`
    (system) and `DataUsage`, `DataUsageProvider { state; refresh(); setMonthlyLimit() }` (system).
  - Both are `AppServices` members with inert defaults (`SystemControls.None`, `DataUsageProvider.Unavailable`),
    so existing fakes compile unchanged; `AppGraph` overrides them.
  - Section 6: exported surface unchanged; network security config added
    (`res/xml/system_network_security_config.xml`).
