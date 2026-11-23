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

- **Corrections (2026-11-23).**
  - The ROM does send `com.unibroad.AudioFocus` (from `MediaFocusControl.requestAudioFocus`) when an app newly
    takes audio focus from another holder: Spotify at 12-22 12:36:59 and 12:50:39, FM radio at 12:54:15. A
    pause/play inside an app that already holds focus sends nothing (the 11:55 test). So the stock Auto switch
    does fire; only the canbox's AUX command fails.
  - The canbox reports `source--RADIO` in every log we have, including 12-23 10:13-10:20 after the owner had set
    AUX by hand and Spotify played. `source--AUX` has never been seen. The music card's "The car is on Radio"
    hint therefore shows even on AUX (screenshot 12-23 10:20). r2 and r3/home still have the hint.
- **Owner (2026-11-23).** "Just set it to aux for now", no alert on the Home screen when on AUX, and maybe an AUX
  button on the bottom-left card. An AUX button needs a command the car accepts; none found yet.
- **Plan change.** Remove the hint (and its "Open the car's radio" button) from the music card before the r3
  install. Done on branch fix/car2 (on top of r3/home), with a test that no hint shows while the car reports Radio.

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

## 4. CLA Home, Waze and Spotify force-stopped while parked

- **Evidence.** `ActivityManager: Killing ... stop com.spotify.music` at 12:02:35, `stop com.waze` at
  12:08:43, `stop app.clahome` + Spotify at 12:09:13. Same pid for the stock launcher; uptime unchanged (no
  reboot). The log ring is wiped every few minutes on this unit, so the trigger isn't visible.
- **Cause (confirmed 12-22 12:45 from a live log).** Every ACC off: the stock `enterAcc` runs `stopOtherAPP`, which
  force-stops every non-stock task (CLA Home, Waze, Spotify), then shows its own Launcher. Same before any of our
  changes (10:43, 10:59). Round 3 `WakeRecovery` brings Home back at the next wake; fix/car2 adds the stock media
  restore (entry 5).
- **Effect.** On restart Waze showed its full-width splash (the known cold-start bug, fixed on fix/r2). Two HOME
  presses re-docked it.
- **Status.** Fix in the r3 + fix/car2 install; verify on the car.

## 5. The unit's own FM radio app opens at start-up and takes the audio

- **Symptom (2026-11-23 10:05).** First screen after ignition: the unit's FM radio app (`com.android.fmradio`,
  not the car's radio) full screen. Spotify silent although the owner had set the car to AUX.
- **Evidence.**
  - 12-22 12:53:55 ACC off: enterAcc, the stock launcher kills our apps and SystemUI Recents ends up focused.
  - 12-22 12:54:14 `START ... cmp=com.android.fmradio/.FmMainActivity flg=0x10300000` (launched from Recents),
    FmService takes audio focus, the ROM's focus broadcast makes the stock launcher save `packageName` =
    com.android.fmradio and `MEDIA_TYPE` = 5 (after enterAcc had already run, so nothing reset it).
  - 12-23 10:05:53 (about 20 s after boot) the stock `recoverMedia` ran `startAppByPkg(packageName)`: usagestats
    `MOVE_TO_FOREGROUND com.android.fmradio`. FmService held the audio focus; Spotify was not running.
  - Fixed live at 10:19: force-stop FM radio, HOME, media PLAY key (Spotify resumed in the background).
- **Not covered by round 3.** r3 `WakeRecovery` brings Home to the front only when the stock Launcher is in front
  after a standby in the same boot. Here another app was in front, after a cold boot. The same path also
  reopens Spotify full screen at the next start if it was playing at ACC off (stock `packageName` = Spotify).
- **Fix plan.**
  1. Disable the unit's FM app (`pm disable-user`, reversible; the car's own tuner stays the radio). Done
     2026-11-23 ~10:25 with the owner's OK ("fix it"). Undo: `pm enable com.android.fmradio`.
  2. In CLA Home: when the stock logs `ENTERACC: VariableManage.musicType = 5` (it is about to reopen its last
     media app), at wake or boot, bring Home to the front about 2 s later and let the music keep playing in the
     background. Not for CarPlay, calls or reverse. Done on fix/car2: `ENTERACC` tag read, `StockEvent.MediaRestore`,
     `WakeRecovery` restore checks at 3 s and 8 s, resume via the card's play.
- **Status.** Fixed on fix/car2, to verify on the car after the install.

## 6. Start-up fix didn't run after an off/on (build 1073)

- **Evidence (11-23 10:59-11:01).** The stock force-stop at ACC off; Android restarted our process only to rebind
  WazeNotificationListener (and a HomeActivity process start). Nothing called `AppGraph.start()`, so CarCoreService
  and the log reader were down; the live `ENTERACC: VariableManage.musicType = 5` at 11:01:14 went unseen and Spotify
  stayed full screen, paused.
- **Fix (build 1075, installed 11:18).** WazeNotificationListener.onCreate starts the app graph.
- **Status.** Owner off/on test pending.

## 7. Waze full screen after a wake

- **Evidence (11-23 11:04).** Cold start after the stock force-stop: the splash moved MainActivity to the main
  display; four pull-backs failed during Waze's own start-up, the guard gave up, and nothing acted until two HOME
  presses at ~11:06 (then one start docked it in 1 s).
- **Status.** Fix in progress (branch fix/car2-waze).

## 8. No sound after an off/on (11:06)

- **Evidence.** Spotify playing with focus, music stream not muted, the stock launcher's normal "music started" path
  (same as 10:20 when it was heard). The canbox always reports Radio, so the car's source can't be read. Owner rebooted
  and it played again. Likely the car's own source/volume; not confirmed.
- **Status.** Watch.

## 9. Owner requests and findings, 11-23 ~11:15

- **Waze typing.** The full-width keyboard on a 1920 px screen is hard to use. Done: default keyboard switched to
  Gboard (installed), whose Floating mode gives a small movable keyboard. Owner to try.
- **Boot animation.** `/system/media/bootanimation_38.zip` (Mercedes; 39 = AMG, 40 = 1024x600), chosen by
  `sys.bootlogo.index`. Done: `deploy/bootanim-off.sh` (our init file sets `debug.sf.nobootanimation=1`; files left in
  place; undo `deploy/bootanim-restore.sh --backup deploy/backups/20261123-112150-bootanim`). A static firmware logo
  may still show first. Own splash later.
- **Spotify sign-in.** The only WebView provider is `com.android.webview` 66 (AOSP); Play can't update it, and the
  sign-in keeps its WebView >= 80 floor. Chrome installed from Play; sign-in via Chrome in progress (fix/car2-signin).
- **Quick controls "No phone connected"** while the phone is connected: connect lines missing from the start-up seed
  after our restarts. Fixed on fix/car2-btphone (evidence lines + boot-scoped saved phone).
- **Up next covers / current art missing:** only shared bitmaps were used. Fixed on fix/car2-art (icon URIs, allowlisted
  CDN hosts, one diagnostic line per source).
- **Phone off the right-hand rail.** Done on fix/car2.
