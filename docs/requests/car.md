# Requests from the car area

Background for all of these: `docs/car-data.md` sections 4 and 7 (verified in the decompiled stock launcher).

## system: ignore the HOME intent the stock launcher injects (G4)

- **Status:** done (merge): `HomeActivityDelegateImpl.onNewIntent` skips `navigate(HOME)` while `StockHooks.isInjectedHomeExpected()`; tested in `SystemAndroidTest.theHomeKeyTheStockLauncherInjectsKeepsThePage`. PageKeeper stayed as a second guard until the expert review fixes (2026-11-21) removed it: it could only undo a deliberate Home (docs/REVIEW.md #14).
- **What:** in `system/HomeActivityDelegateImpl.onNewIntent`, navigate to `Page.HOME` only when the stock launcher isn't expected to have injected it:
  ```kotlin
  override fun onNewIntent(activity: ComponentActivity, intent: Intent) {
      if (!intent.hasCategory(Intent.CATEGORY_HOME)) return
      if ((graph.stockLauncher as? StockHooks)?.isInjectedHomeExpected() == true) return
      graph.navigator.navigate(Page.HOME)
  }
  ```
  (`app.clahome.core.StockHooks`, new file in this branch.)
- **Why:** every `changeMenu` command that opens a stock screen (Original screen, Car radio, Phone, Settings, BT music) makes the stock MainService inject KEYCODE_HOME first (message 1036). We are HOME, so today that resets the page to Home: after "Original screen" on the Car page the user comes back to Home, not the Car page (REQUIREMENTS G4). Same when `ensureRunning()` starts the stock MainService (its onCreate injects HOME).
- **Workaround until then:** `car/PageKeeper.kt` restores the previous page if it jumps to Home inside the 2.5 s window. It works, but the page flips Home and back for a frame; the guard above avoids that.

## ui (HomeActivity) or system: wake the screen on touch (B14)

- **Status:** done (merge): `HomeActivity.dispatchTouchEvent` wakes the screen on ACTION_DOWN and consumes the whole gesture while `StockHooks.screenOff`.
- **What:** while `(graph.stockLauncher as? StockHooks)?.screenOff?.value == true`, the first touch must call `StockHooks.wakeScreen()` (and can be consumed). E.g. in `HomeActivity.dispatchTouchEvent`:
  ```kotlin
  override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
      val hooks = appGraph.stockLauncher as? StockHooks
      if (hooks != null && hooks.screenOff.value && ev.actionMasked == MotionEvent.ACTION_DOWN) {
          hooks.wakeScreen()
          return true
      }
      return super.dispatchTouchEvent(ev)
  }
  ```
- **Why:** `main_close_screen` switches the backlight off through the MCU without setting the stock launcher's own "screen closed" flag, so nothing in the stock OS wakes it again (`ChangeMenuReceiver` → `SendMCUData.closeOrOpenScreen(true)` directly). The Settings row says "Tap the screen to wake it". Car keys, incoming calls, safety alerts and the ACC wake already wake it from the car area.
- **Workaround until then:** any steering-wheel or knob key wakes the screen.

## ui: long-press Home on the rail turns the screen off (B14)

- **Status:** done (audit/ui): the rail's Home item long-press calls `graph.stockLauncher.closeScreen()`.
- **What:** a long press on the rail's Home item calls `graph.stockLauncher.closeScreen()`. Today only Apps → Settings → "Screen off" does.
- **Why:** REQUIREMENTS B14.

## ui: show the new car data fields

- **Status:** done (audit/ui + merge): radar on the Car page (audit/ui); `CarState.stale` (grey "No signal" pill, dimmed values, Car page status lines), `Climate.on` ("Off" on Home, the Car page and the climate card) and `SourceHealth.framesPerSecond` (About and diagnostics) at the merge.
- **What (all additive fields with defaults, in `core/Car.kt`):**
  - `CarState.stale`: the log source has been silent for 15 s, every value is the last one seen. Show it (e.g. the car card pill "No signal" in grey instead of "All closed", values dimmed). Note `UiModule.displayed()` must keep this field (it strips frame time today). REQUIREMENTS E6.
  - `Climate.on`: false = the climate system is off; the temperatures are only set points. Show "Off" on the climate card/overlay instead of "AUTO · A/C ..." (the capture's climate is off). REQUIREMENTS B7.
  - `SourceHealth.framesPerSecond` (also in `SourceHealth.detail`): show in About and diagnostics next to "last frame". REQUIREMENTS E6.
  - `CarState.radar` (0x04/0x05, level = ceil(raw/15), 12 = clear): not shown anywhere yet. REQUIREMENTS B16 (Car page).
  - `CarState.avgSpeedKmh` and `tripTimeMin` are now computed (this CAN box doesn't report them); range stays null with the engine off and fuel is never reported on this car (no field exists): keep "—"/hidden for nulls.

## ui: lint error in UiModule.kt:142 (pre-existing)

- **Status:** done (audit/ui): the state is collected as a State and read through `derivedStateOf`; lintDebug has 0 errors.
- **What:** `collectAsStateWithLifecycle(displayed(graph.carData.state.value))` reads `StateFlow.value` in composition (lint `StateFlowValueCalledInComposition`, the only lint error in the build). E.g. `remember { graph.carData.state.map(::displayed).distinctUntilChanged().stateIn(...) }` or read the initial value inside `remember { }`.
- **Why:** `lintDebug` must have 0 errors. Not in the car area, so not fixed here.
