# Car data, inputs and stock-launcher control (car area)

What the `app.clahome.car` package reads, how it decodes it, and what it can and can't know. Every claim is
checked against the three captures in `docs/fixtures/logs/` and the decompiled stock launcher
(`com.touchus.benchilauncher`, read-only reference). Items marked **DEVICE-VERIFY** need a check on the car.

## 1. Source: the stock launcher's log

One `logcat` child process (`car/logcat/LogcatReader.kt`), fixed argv, no shell:

```
/system/bin/logcat -b main -v time -v uid -s listenlogread:D com.touchus.benchilauncher.MainService:D \
    driverlog_canbox:D com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:D
```

- **Origin (I2):** any app can log with these tags. `-v uid` makes logcat print the writer's uid
  (`... D/listenlogread( 1000: 2099): ...`); logd takes it from the socket credentials, so it can't be forged.
  The stock launcher is `sharedUserId=android.uid.system`, uid 1000: once uids are seen, only those lines count
  (`LogOriginFilter`); the rest are dropped and counted in diagnostics. A logcat that prints no uid field degrades
  to accepting lines ("uid unchecked"). DEVICE-VERIFY that the stock lines show 1000.
- First a `-t 5000` dump seeds the state (doors, lights, climate, phone connection, and ACC: the last
  `onEnterStandbyMode` / `onWakeUp` or the base info's `iAccOpen`). Seeded lines never produce key events, ACC events
  or calls (they may be old), show as stale until a live line arrives, and never mark the source healthy.
- Then the follower starts from the last seeded line's timestamp (`-T '<MM-dd HH:mm:ss.mmm>'`); after a logcat
  death it restarts with backoff (1 s doubling to 30 s) from the last line it delivered, so the gap is replayed.
  Lines more than 2 s behind the wall clock are state-only (a key pressed while logcat was down never acts late;
  a replayed ACC line updates the standby flag without an event).
- The duplicate `CanboxParse` tag (same frames, logged twice) and the MCU frames (`driverlog`) are not read.
- About 3 CAN frames and 1.5 decoded lines per second in the captures: one blocking reader thread, parsing
  without regex, state published only on change (or every 5 s for the frame time).
- Nothing logs line content (the BT lines carry numbers and phonebook names). Unknown CAN frame types are
  logged once per type (hex only), so they can be checked on the car.

The pid in each line identifies the stock process (`CarLogPipeline.stockPid`); a new pid means it restarted.

## 2. Raw CAN-box frames (`driverlog_canbox`, `canboxParse:[2e...]`)

Frame = `2E type len payload... checksum`, checksum = `~(type + len + payload)`. Ported from the non-Smartpie
path of `CanboxParse.canProtocol`. Byte numbers below are buffer indices (payload starts at 3).

| Type | Stock analyzer | Decoded as | In the captures | Status |
| --- | --- | --- | --- | --- |
| 0x01 | analyzeCarBasePro | b3: bit4 power, bit3 P, bit2 reversing, bit1 low beam, bit0 ACC; b7 speed (0xFF = none) | 5 (ACC dip 17:06:56-17:07:33) | Verified (ACC, low beam match the decoded lines) |
| 0x02 | analyzeIdriverPro | b3 `EIdriverEnum` code, b4 0 up / 1 down / 2 long | 41 (knob session) | Verified key for key against `onHandleIdriver` (KeyCrossCheckTest). Diagnostics only (see 4) |
| 0x03 | analyzeAirInfo | b3: bit7 on, bit6 A/C, bit5 = 0 recirc, bit4/3 auto, bit1 max defrost; b4 fan (0-7, +0.5 bit3); b5/b6 left/right = 15 + n/2 °C | 1 (after wake) | Verified against the decoded line (20.0/20.0, off, auto, recirc) |
| 0x04 / 0x05 | analyzeRadarInfo | rear / front, 4 sensors: level = ceil(raw/15); idle raw 0xA6 = 12 | 1 each | Idle value verified; obstacle scale **DEVICE-VERIFY** |
| 0x06 | analyzeCarBasePro1 | b3: bit7 front right, bit6 front left, bit5 rear right, bit4 rear left, bit3 boot, bit2 bonnet, bit1/0 seatbelt not fastened | 2 | Verified: physical sides (`isLeftRudder` true; bit 6 = passenger door in RHD). Front RIGHT = driver |
| 0x07 | analyzeCarRunningInfoPro1 | b3 speed, b4-5 RPM | 0 | Ported, unseen |
| 0x08 | analyzeTimePro | b3 year-2000, b4 month, b5 day, b6 bit7 12 h + hour, b7 minute | ~125 | Verified (2026-11-20 17:04 at 17:04:01). The stock launcher sets the system clock from it; we only decode it |
| 0x0A | (none on this path) | Unknown | 1 (after wake) | Logged as unknown |
| 0x12 | analyzeOriginalCarPro | b3: 1 = Android, 2 = original Audio 20 screen; b4 source code | ~47 | Verified both values (wheel session: SPEECH flips to original) |
| 0x35 | analyzeCarRunningInfoPro | b3 fog/low/high beam; b4 bit0 handbrake, bit1 foot brake; b5-6 range km (0 or ≥ 2047 = none); b7-8 RPM (0x3FFF = none); b9 outside temp = n/2 - 40 °C; b10-13 odometer in 0.1 km | ~130 | Verified: 29.0-29.5 °C, handbrake, low beam, 70,129 km. Range reads 0 with the engine off: **DEVICE-VERIFY** with the engine running |
| 0x36 | analyzeCarRunningInfoPro2 | b3-4 RPM, b5 speed | ~125 (one per ~2.56 s) | Identified: matches the stock decoder, 0x35's RPM marker and the 0 km/h on the cluster. It is the regular speed source (0x01 only arrives on change). Speed while driving and its rate: **DEVICE-VERIFY**. At ~0.4 Hz the lockouts can engage up to ~2.5 s late; if the rate stays that low while driving, blend GPS speed (1 Hz) when the CAN sample is older than 1.5 s (deferred until the rate is measured) |
| 0x37 | analyzeSCarPanelInfo (sport, ESP) | Unknown | 0 | Not in any capture: logged as unknown, so ESP and Sport stay "not reported" (hidden). **DEVICE-VERIFY** if it ever appears |
| 0x7F | analyzeCanboxPro | ASCII `LY-Benz-V242,B7,83,F0,A4` | ~125 | Only the first field is a version: the last counts minutes, the second follows ACC (B7/37). `canboxVersion` = first field |

Values the stock UI treats as invalid become `null` (range, RPM 0x3FFF, temperature outside -40..87.5, speed
above 250). Raw frames win over decoded lines per category for 5 s.

**0x35 carries no speed**, whatever REQUIREMENTS E2/B6 imply (`analyzeCarRunningInfoPro` has no speed field): speed
comes from 0x36 (and 0x01 on change). Driving state fuses it with GPS (`car/DrivingStateProviderImpl.kt`
`SpeedFusion`): stale CAN speed never counts, GPS takes over, and with no fresh source the lockouts hold their last
state. GPS also overrides a CAN speed that keeps reading 0 while GPS has reported more than 10 km/h for 5 s.

**Not on this CAN box at all:** fuel level (the cluster showed about half a tank in the captures; neither the
frames nor the stock `CarRunInfo` carry it), fuel consumption and average speed (Smartpie protocol only),
gear P (`iInP` is always false, so the gear is UNKNOWN except R), TPMS (see 5). The UI hides what never comes: the
Home car card's Fuel slot shows the average speed instead (unless a CAN box ever reports consumption), and the Car
page drops the "Average fuel" cell.

**Computed by us** (`decode/TripComputer.kt`): trip time (since the first frame after boot; every ignition-on
is a cold boot) and average speed (trapezoidal distance from the CAN speed / trip time). A trip survives ACC
dips shorter than 15 min (the capture has a 35 s one at engine start).

## 3. Decoded callback lines (fallback and events)

`<<<onCarBaseInfo`, `<<< onCarRunningInfo`, `<<<onAirInfo`, `<<<onOriginalCarView`, `<<< onShowOrHideCarLayer`,
`<<<onHandleIdriver`, `<<<onWakeUp`, `<<<onEnterStandbyMode`, `<<<onCanboxInfo` (tag `listenlogread`, or
`com.touchus.benchilauncher.MainService` with a `listenlogread` prefix).

- `onCarBaseInfo` (every ~2.2 s) is the fallback for doors, lights, handbrake, reverse and TPMS.
- **Layers** (`ECarLayer`, the MCU's video switch) are authoritative for what covers Android:
  ANDROID / SCREEN_OFF = nothing; REVERSE, REVERSE_AHD1-4, REVERSE_360(_1), VGA_360_1/2, ADH_360,
  ORIGINAL_REVERSE = reverse; ORIGINAL, BT_CONNECT, RECORDER, DV, DTV = original screen; QUERY = no change.
- The CAN box's original-view flag (0x12 / `onOriginalCarView`) repeats every few seconds, so it only counts
  when it changes. A repeated stale "original" can't re-hide the overlays once the layer is back on ANDROID.
  When unsure we prefer "Android visible": a wrong "covered" would hide safety alerts.

## 4. Steering wheel and console knob

The stock `MainService.handleKey` logs `<<<onHandleIdriver` for a key only when it acts on it:
knob turns and volume keys on every frame (turns are BTN_DOWN only), every other key once on release
(BTN_LONG_PRESS just arms a flag). It then, while another app (us) is in front, injects:
LEFT/TURN_LEFT → DPAD 21, RIGHT/TURN_RIGHT → 22, UP → 19, DOWN → 20, PRESS → 23, BACK → 4,
HOME → 3. Answer/Hang up: answer/hang up during a call (`iIsCallingInButNotalkingState || isCalling`),
otherwise **nothing**. SPEECH: flips to the original screen. With reverse or the original screen up
(`iIsInReversing || !iIsInAndroid`) it drops every key after logging it.

So input comes from the log (turn and slide are distinct there), and the HomeActivity delegate swallows the
injected DPAD/BACK duplicates while the log is healthy (system area). `KeyPolicy` + `InputMapper`
(`car/InputRouterImpl.kt`):

| Key | Our action |
| --- | --- |
| Answer / Hang up, no call | Next / previous track, app-wide (the stock launcher does nothing then) |
| Answer / Hang up, call ringing or active | Nothing (the stock launcher answers / hangs up) |
| … with reverse or the original screen up | We answer / hang up through the stock BT service (it drops the key there) |
| Knob turn / slide up-down (owner decision 2026-11-21) | `FocusNext`/`FocusPrev`, `ScrollDown`/`ScrollUp`: the UI switches the rail tab (one per detent; a fast spin such as the capture's 8 detents in 0.8 s is coalesced into one page change) or, inside a page, moves the focus ring |
| Knob slide left/right | Previous / next track on every page, at most 1 per 500 ms; nothing during a call |
| Knob push | Play/pause on Home and Media; elsewhere enter the page, then open the focused item |
| Knob BACK / star | Back (inside a page: leave the page level) / Home. Star while a stock screen is in front: bring our Home back |
| Knob BACK / star with a 360° view we opened (not in reverse gear) | Close the 360° view |
| Any knob key under reverse / original screen | Ignored, so the page underneath stays put (G4) and the knob drives the Mercedes screen alone; the wheel track keys still work |
| Volume +/- , mute | Stock behaviour; we show the volume pill (mute mirrored from the stock rule: MUTE toggles, VOL unmutes) |
| SPEECH | Nothing (owner decision; the stock flip to the original screen is left alone) |
| Any key while we switched the screen off | Wakes the screen (and nothing else) |

## 5. TPMS, lights warning, safety

- **TPMS**: `psi_*` are only filled by the Smartpie 0x0D frame; on this car they're the bean default 260.
  Supported only after 3 reports in a row with all four in 1.2-4.5 bar and not all 260; then sticky.
- **Safety alert** while moving (hysteresis below): any door, boot, bonnet, seatbelt warning, handbrake.
- **Lights left on when parked** (parked = 0 km/h and handbrake on or P): warn at once when the driver's door
  (front right) opens with the lights on; warn after 2 min with the engine known off, but only if this CAN
  box has ever reported a real RPM (every capture reads 0x3FFF, which then says nothing). **DEVICE-VERIFY**
  whether RPM is reported with the engine running.
- **Moving**: on above 5 km/h at once; off after 3 s below 3 km/h. Night = low beam.

## 6. Calls (E4): the BT module log

Tag `com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2`, prefix `tag-bt2`
(`BluetoothProtocolAnalyzer2.analyze`). Mapping in `decode/CallTracker.kt`:

| Log line | Module message | CallState |
| --- | --- | --- |
| `ID: onIncomingCall() <number>` | incoming call (number may be empty) | Ringing |
| `IR: onPhoneCallingOut() <number>`, `IC: onCallOut()` | dialling | Dialing |
| `IG: 已接通-----------` | connected | Active |
| `IF: 挂机------------` | hung up | Idle (+ recent entry: missed / outgoing / incoming) |
| `MG: onPhoneStatus() <s>` | `MG<d>`, d → `PhoneStatusProtocol.setPhoneStatus`: 0 INITIALIZING, 1 UNCONNECT, 2 CONNECTING, 3 CONNECTED, 4 CALLING_OUT, 5 INCOMING_CALL, 6 TALKING | INCOMING_CALL → Ringing, CALLING_OUT → Dialing, TALKING/MULTI_TALKING → Active, CONNECTED/CONNECTING/UNCONNECT/INITIALIZING → Idle |
| `IA: HFP断开` / `IB: HFP连接成功` | HFP down / up | phone disconnected (call ends) / connected |
| ` hexstring: MX0<12-char address><name>` | connected device | `connectedPhone` = name |
| `PB: name=<n> number=<x>`, `PD: ...` | phonebook / call records | caller names (memory only, last 9 digits match) |
| `MI: -+- <title>...`, `MA: 音乐暂停中/连接成功`, `MB: 音乐播放中`, `MU: 2` / `MU: 3` | BT music info / paused / playing | live only: evidence of a connected phone |
| `MY: A2DP断开`, `MU: 1` | A2DP down / music disconnected | not evidence (logged right after `IA:`) |

**Connected phone after our own restart (car 2026-11-23).** The connect lines (`IB:`, `MG3`/CONNECTED, `MX0`) are
logged only when the phone connects; this unit's log ring is wiped every few minutes, so after a deploy, crash or
the stock force-stop at ACC off the start-up seed usually lacks them and Quick controls said "No phone connected"
with the phone connected. Now (`CallTracker`, `PhoneStore`, `CarLogPipeline`):

- **Evidence**: a *live* music line above, or a live call line (`ID:`, `IR:`, `IC:`, `IG:`, `MG` INCOMING_CALL /
  CALLING_OUT / TALKING), counts as connected. Name = last `MX0` name seen, else "Phone". In the 2026-11-22/23
  captures these lines never appear between `IA:`/`UNCONNECT` and the next `IB:`. Replayed ones are not evidence.
- **Saved phone** (device-protected prefs `car_phone`): written only from live lines (connect or evidence; the time
  refreshed at most every 5 min), cleared on any `IA:`, `UNCONNECT`, `INITIALIZING` and on `onEnterStandbyMode`
  (live or replayed). At start it is restored only if saved in this boot (`BootId`) and confirmed live within the
  last 4 h, then the seed can still clear it. The captures show `IA:` + `UNCONNECT` within a second of every ACC
  off and `IS:`, `IA:` a few seconds after every wake, so a stale restore ends at the next wake at the latest.

This matches the stock BluetoothService's own idea of "in a call" (`iIsCallingInButNotalkingState` set by
incoming/calling-out, cleared by connected/connecting/talking; `isCalling` set by talking/incoming), which is
what decides whether the wheel keys answer or skip tracks.

The captures contain no call (only HFP connect attempts: `IV`, `IA`, `MG2`/`MG1`), so the call lines are
taken from the decompiled analyzer and unit-tested with its exact strings. **DEVICE-VERIFY** with a real
incoming and outgoing call. Limits: lines replayed at start-up never start a call (if our process restarts
mid-call, the card appears on the next status line); a ringing/dialling state with no BT traffic for 2 min
is dropped. Answer/hang up from our UI go to `BluetoothService.assistantReceiver` (`com.unibroad.voiceassistant.analyticCmd`, cmd 1015).

## 7. Stock launcher commands (`car/StockLauncherImpl.kt`)

`com.unibroad.menu.changeMenu` with extra `pos`, package-targeted. Facts from the decompiled code:

1. **`launcherHandler` must not be null.** `ChangeMenuReceiver` ignores every command while
   `LauncherApplication.launcherHandler` is null, and only `Launcher.onCreate` sets it. MainService (CAN/MCU,
   BT) is sticky: after a stock process restart it can run with no Launcher, so CAN frames flow and every
   command is silently dropped. We therefore **prime**: unless we know the Launcher ran in the current stock
   process (pid from the log, remembered per boot), start it, wait 1.5 s, send, then return to our Home.
2. **HOME injection.** `main_original`, `main_radio`, `main_phone`, `main_setting`, `media_bluetoothmusic`,
   `main_instrument` go through MainService message 1036: inject KEYCODE_HOME, then `Launcher.goToIcon` after
   200 ms. We are HOME, so that re-launches us. `StockHooks.isInjectedHomeExpected()` is true for 2.5 s so the
   HomeActivity delegate ignores that HOME intent (G4). A Home the driver asks for (rail, knob star, knob Back)
   inside the window is never undone (the old `PageKeeper` did exactly that and was removed after the review).
   MainService's own start (from priming or `ensureRunning`) injects HOME too.
3. **Stock screens** (phone, settings dialog, BT music) are fragments/dialogs inside the stock Launcher
   activity, which is behind us after that injected HOME: we bring it to the front 0.9 s after the command.
   With the stock Launcher in front, the knob star is handled by the stock launcher itself (no HOME injection),
   so our router brings our Home back.
4. **Direct MCU commands** (`open360`, `360left/right/back/qian`, `close360`, `main_close_screen`,
   `main_open_screen`) need only the primed receiver.
5. **Screen off.** `main_close_screen` switches the backlight off without setting the stock launcher's own
   "screen closed" flag, so nothing in the stock OS wakes it (not even an incoming call). We track it
   (`StockHooks.screenOff`) and send `main_open_screen` on any car key, an incoming call, a safety alert, the
   next ACC wake, or a touch (UI hook).
6. **360° view** opened by us: closed by knob BACK/star (never in reverse gear), when the camera layer goes back
   to Android, above 20 km/h, or forgotten after 10 min.
7. **MCU wake/standby**: runtime-registered receivers (manifest receivers of a targetSdk 28 app miss implicit
   broadcasts) for `com.unibroad.mcu.wakeUp` / `enterStandbyMode`, which require `INTERNAL_SYSTEM_WINDOW` from the
   sender (the stock MainService sends them from the system uid; no other app holds it), and for
   `com.zjinnova.zlink` (a normal app: untrusted, known actions only, bounded `[A-Za-z0-9_-]` tokens), plus the log's
   `onWakeUp` / `onEnterStandbyMode`. The same ACC event from both paths within 5 s counts once.
   At ACC off the stock `enterAcc()` force-stops every package with a task, ours included, and Android restarts our
   HOME at once: the new process rebuilds the standby flag from the seed (and the value saved earlier in this boot,
   device-protected storage, boot id from `/proc/sys/kernel/random/boot_id`) without emitting events.
8. **Watchdog** (`ensureRunning`): starting the stock Launcher covers the screen, so only while our Home is in
   front and the car is parked, only when no live CAN line has arrived for 10 s, at most once per 10 min, and never
   again in this process after 2 launches with no frames (diagnostics then says so).
9. **The stock floating ball.** `MainService.onCreate` (and `Launcher.onPause`) start `NavigationBarUtil`'s 2 s
   loop, which shows `FloatingBallLayout`: a system-uid `TYPE_SYSTEM_ALERT` window at the left edge, vertically
   centred. With the rail at the right edge (2026-11-21) that is our info column, over the gap between the time and
   car cards (y 348-372), where Home has no touch target. Nothing in our app can hide a system-uid window, and the
   stock OS stays as it is. The ball remembers where it is dragged (stock prefs `config.xml` keys
   `mLayoutx`/`mLayouty`): leave it, or drag it to the bottom-left corner; never to the right edge, over the rail
   (owner setup, docs/STATUS.md).
   DEVICE-VERIFY its size and whether it shows over our HOME.

Timings (1.5 s prime, 0.9 s front delay, 2.5 s guard) come from the code paths above: **DEVICE-VERIFY**.

## 8. Health (E6)

`SourceHealth`: source `logcat`, status STARTING / OK / STALE (no message for 15 s) / ERROR (logcat
restarting), last frame time, restarts, frames per second (10 s window), detail `CAN box LY-Benz-V242 · 2.9 frames/s`.
`CarState.stale` is true while STALE: values are the last ones seen.

A second source (the "data bridge", E5) plugs in through `FallbackCarDataSource(scope, listOf(logcat, bridge))`:
the first healthy source wins.
