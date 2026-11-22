# Car test 2: bugs found on the car (round 2 / round 3 cycle)

Started 2026-11-22. Each entry: symptom, evidence, cause, status. Fixes land on top of r3/home unless urgent
and isolated. Fictional names only; no real places, people, numbers or track titles.

## 1. The car stays on Radio; the owner switches the Audio 20 to AUX by hand every time

- **Symptom.** Spotify plays on the unit but nothing is heard until the owner picks AUX on the car. The music
  card shows "The car is on Radio. Switch it to AUX to hear this." (build 1039).
- **Evidence (2026-11-22 11:44, build 1039).**
  - Stock log: `onOriginalCarView: source--RADIO`, `onCanboxInfo info--LY-Benz-V242,...` (LY canbox).
  - Stock `launcher.xml` prefs: `connectType=1` (AUX), `rowNum=1`, `naviExist=0`, `radioType=0`, and **no
    `test` key**.
  - Zero `>>>LY forceRequestAUX` lines in logcat: the stock launcher never asked the car for AUX.
- **Cause.** The stock MainService has an automatic AUX switch. When a non-navigation app takes audio focus
  (`unibroadAudioFocus`), `btMusicConnect()` sends `SendCanData.forceRequestBTAudio3(hasNavi, row)` on LY
  canboxes (canbox frame `2E A6 03 01 NN RR CS`). It does this only when `VariableManage.isTestOpen` is false.
  `isTestOpen` comes from the `test` pref, which defaults to **true**. In the hidden Benz config dialog
  (stock Settings, double-tap the config spot, `ConfigSetDialog1`) that pref is the "Connection" row's
  **Manual / Auto** choice: Manual = true. With no `test` key the unit runs as Manual, so the automatic
  switch never runs.
  - Neither r2 nor round 3 covers this. Our card only shows the hint.
- **Owner rule (2026-11-22).**
  - The car is on AUX by default.
  - Radio only when the owner picks it (the car's Radio button or our Mercedes tile). Radio then keeps playing,
    also on the CLA Home screen.
  - As soon as anything plays on Spotify or YT Music (on the unit or on the phone over Bluetooth), the car
    switches back to AUX silently: no hint, no alert.
- **Tests on the car (2026-11-22 11:55-12:00).**
  - Set Connection to **Auto** (remote taps, owner present). `launcher.xml` now has `test=false`. Connection
    stays **USB** as the installer set it.
  - Spotify pause/play: `MediaFocusControl requestAudioFocus ... callingPack=com.spotify.music`, but **no
    `unibroadAudioFocus` line**. This ROM never sends the `com.unibroad.AudioFocus` broadcast the stock
    launcher listens for, so the Auto switch never fires on its own. This is the second reason it never
    switched.
  - Sending the broadcast by hand
    (`am broadcast -a com.unibroad.AudioFocus --es pkgName com.spotify.music --ei durationHint 1`) makes the
    stock launcher run its normal path: `Audio type is AUX`, `>>>LY forceRequestAUX,hasNavi = true,row = 1`.
    **The car stayed on RADIO.**
- **Remaining suspect.** The canbox config doesn't match the car.
  - Connection = USB. In the stock dialog, only AUX/TV show the "original navigation have / not have" and
    "row" settings that describe the car's media menu.
  - The command went out with `hasNavi = true, row = 1`.
  - The car's own source reads AUX when the owner switches by hand, so the physical link is AUX.
  - Next: set Connection to AUX with the right navigation (have / not) and AUX row, then repeat the broadcast
    test. Needs the owner: factory navigation yes/no, and AUX's position in the car's media list.
- **Code plan (on top of r3/home).**
  - A car-audio policy in CLA Home sends `com.unibroad.AudioFocus` (pkgName = the playing app) when
    Spotify / YT Music / BT music starts playing while the car source is not AUX.
  - It also sends it when CLA Home comes to the front, unless the owner deliberately picked Radio.
  - A deliberate Radio pick is detected as: a source change we didn't request, or our Mercedes tile. It holds
    until the next play on the unit or phone, or the next drive.
  - Drop the "Switch it to AUX" hint from the music card.
  - Side effect: the broadcast also makes the stock launcher save `packageName` (its last media app) and
    `musicType=5`.
- **Canbox sweep (2026-11-22 12:20-12:41, car on Radio, owner present).**
  - Connection changed **USB -> AUX** ("AUX exist?" answered YES). Then the broadcast was sent for every
    "Audio row" 0-7, with "Navigation" YES and again with NO. Each time the stock launcher sent
    `>>>LY forceRequestAUX,hasNavi = <yes/no>,row = <n>`, and the car kept reporting `source--RADIO`.
    Row 6 (navi YES) and row 5 (navi NO) were skipped by a mis-tap; every other combination was tried.
  - **Conclusion.** The LY canbox's AUX request does not switch this car, whatever the row or navigation
    setting. The CLA Home broadcast plan alone can't fix this.
  - Settings left as: Connection **AUX** (was USB), **Auto** (was Manual), Navigation YES, row 1, Screen param
    NTG5.0 800x480. Revert path: same Configure page (Settings, three quick taps above "Navigation").
- **Incident during the test.** The owner accidentally set Screen param to "NTG5.0 1440x540" (12:23:55,
  `setBenzSize type = 3`), which squashed the Mercedes screen. Restored to "NTG5.0 800x480" at 12:36:12
  (`setBenzSize type = 1`, `screenType=0`).
- **Next.**
  1. Next ignition: does the car now start on AUX by itself (Connection = AUX)? Capture the start-up log to
     see what puts the car on Radio at each start.
  2. Ask the seller/installer how LY-Benz-V242 switches a W117 NTG5.0 Audio 20 to AUX.
  3. Until a working switch exists, the music card keeps a quiet hint. The owner wants no alerts, so tone it
     down.
- **Status.** Open. The canbox AUX switch doesn't work; next-start test pending.

## 4. CLA Home, Waze and Spotify force-stopped while parked

- **Evidence.** `ActivityManager: Killing ... stop com.spotify.music` at 12:02:35, `stop com.waze` at
  12:08:43, `stop app.clahome` + Spotify at 12:09:13. Same pid for the stock launcher; uptime unchanged (no
  reboot). The log ring is wiped every few minutes on this unit, so the trigger isn't visible.
- **Possible cause.** The standby path (ROUND3-SPEC section 10) or a stock clean-up. Not confirmed.
- **Effect.** On restart Waze showed its full-width splash (the known cold-start bug, fixed on fix/r2). Two HOME
  presses re-docked it.
- **Status.** Open. Run a live `adb logcat` capture during the next test.

## 2. Spotify handoff does nothing

- **Symptom.** Music on the phone doesn't continue on the car.
- **Evidence.** Build 1039 has the handoff (start-up, car on, screen on, online, iPhone USB/BT triggers;
  "Continued from iPhone" on the card). But the unit has no `spotify_tokens` prefs: **signed out**.
- **Plan.** Sign in once after the round-3 install (Settings, Spotify account). Round 3 needs a fresh consent
  for its extra scopes anyway, so one sign-in covers both.
- **Status.** Open. Owner action after the r3 install.

## 3. YT Music handoff

- **Request.** Music playing on the phone should continue on the car when the screen comes up.
- **Finding.** YT Music has no public way to read or move playback (only Cast, and the unit isn't a Cast
  receiver).
- **Plan.**
  - The phone keeps playing over the unit's Bluetooth (Benz_0327). The AUX policy (entry 1) switches the car
    to AUX when BT music starts. The card shows the Bluetooth player.
  - Optional iPhone Shortcut: "when Benz_0327 connects, Play".
- **Status.** Open. Needs entry 1 working.
