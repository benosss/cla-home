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
- **Fix candidate.**
  - Set Connection to **Auto** in the stock config dialog. This is a stock setting changed through its own
    UI; nothing is patched or disabled.
  - Then test: put the car on Radio and start Spotify. Expect the log line
    `>>>LY forceRequestAUX,hasNavi = true,row = 1` and the car switching to AUX.
  - If the car lands on the wrong menu item, `naviExist` / `rowNum` need adjusting. `naviExist=0` means
    "has factory navigation".
- **Side effects to watch.**
  - The stock launcher sends the request whenever a non-navigation app takes audio focus.
  - Existing behaviour: when the car leaves AUX, the stock launcher takes main audio focus after 1 s, which
    pauses Spotify, and on LY canboxes it opens the original car view.
- **Status.** Open. Waiting for the owner's OK to switch Manual to Auto.
