# CLA Home: security notes and device hardening (REQUIREMENTS I1-I5, K8)

What protects CLA Home's assets on this head unit, what doesn't, and what the owner can do about the rest. The app-side
measures are implemented; the device-side items are **recommendations for the owner** (DEVICE-STAGE, K8). Nothing
here changes the stock OS, which stays as it is (owner decision).

## What the unit is

- Android 9 (SDK 28) on an MT6771, rooted: `adbd` runs as root on Wi-Fi, port 5678, with no authentication.
- `ro.debuggable=1`, SELinux permissive.
- Signed with the public AOSP test platform key. Any APK signed with that key gets platform-level trust here.

Consequence: anyone who can reach `adb connect <car>:5678` (on home Wi-Fi, or on the iPhone hotspot while the unit is
joined to it) gets root on the unit, even while it is driving. With root they can:
- decrypt the Spotify tokens (root can use the Keystore as our uid),
- read the ntfy topic (root reads every app's private files, including the topic file),
- read the stock launcher's log live: BT phonebook lines, caller numbers, GPS,
- inject input while driving,
- install any APK as a platform-signed system app (the key is public).

No app-side measure can stop root. The device recommendations below are what limits it.

## App-side measures (implemented)

| Asset / input | Protection |
| --- | --- |
| Secrets (Spotify client id, ntfy topic, platform key) | Never in git, logs or screenshots (secret-scanned at every merge). The key files are `@Internal` build inputs; the QR golden encodes a fake URL. |
| ntfy topic (Send to CLA) | Not in the APK, `BuildConfig`, the R8 mapping or any build output: the build never reads it (C6, owner decision 2026-11-21). `deploy/provision-ntfy.sh` writes it into the app's device-protected storage (`/data/user_de/0/app.clahome/files/ntfy_topic`, owned by the app's uid, mode 600, folder 700, SELinux label restored), sending it through adb's stdin, never on a command line; the on-device check prints only OK/FAIL. The app reads it at runtime (`system/sendtocar/NtfyTopicStore.kt`), bounded to 256 bytes and validated; missing or invalid means DISABLED with a fixed, non-secret reason. `DeployScriptsTest` proves, against a fake adb, that it never appears in an adb argument or in the scripts' output. |
| Spotify tokens | Keystore AES-256-GCM with AAD (`media/spotify/TokenStore.kt`); tamper signs out; `allowBackup=false`. |
| Spotify scopes (round 3, 2026-11-22) | The sign-in asks for five scopes (`media/spotify/Pkce.kt`): `user-read-playback-state` and `user-modify-playback-state` (handoff, play on the car) plus `user-read-recently-played`, `playlist-read-private` and `playlist-read-collaborative` (the music card's Recent and Playlists). The granted scope list is stored inside the same encrypted token blob, never on its own; tokens saved before round 3 read as the old two scopes, so those two lists ask for a fresh sign-in. The Media page's playlist view (2026-11-23) needs no new scope: `GET /playlists/{id}` and `/playlists/{id}/tracks` use `playlist-read-private` (a token without it asks for sign-in), `GET /albums/{id}` and `/albums/{id}/tracks` none, `GET /me/player` and `PUT /me/player/shuffle` the two playback scopes; no re-sign-in. Playlist ids go into the path only as base-62 characters. Opened playlists stay in memory only (never on disk) and are dropped on sign-out. |
| Music card lists and covers (`media/picks/`) | The last good Recent and Playlists lists (titles, artists, `spotify:` uris and cover URLs, never tokens and never the playing app's queue) live in `noBackupFilesDir/music_picks.json`, written atomically. Cover images are cached in `cacheDir/picks-covers`, capped at 16 MB (least recently used files go first), HTTPS only, at most 2 MB per image. Signing out wipes the cached lists, the decoded covers in memory and the `picks-covers` directory; a single 401 or 403 keeps the offline copy (only a sign-out or a token without the list's scope wipes it). Logs carry fixed text and counts only, never titles, uris or responses. |
| Spotify sign-in WebView | No JS bridge, no file/content access, HTTPS only. Top-level pages and main-frame requests (form POSTs included) only from Spotify's account hosts; frames only from Spotify and its captcha vendors; refuses a system WebView older than Chromium 80; the web session cookies are cleared however the screen is left. |
| Spotify sign-in via Chrome (2026-11-23) | When the system WebView is older than Chromium 80 (the car's ROM ships AOSP `com.android.webview` 66, which Play Store can't update), the old WebView never loads the login. The same PKCE request opens in Google Chrome instead, only if Chrome is installed, on and at least Chromium 80 (`media/spotify/BrowserSignIn.kt`; package-targeted intent, never a chooser); otherwise the screen asks for Chrome from the Play Store. Chrome's `clahome://callback` redirect reaches `SpotifyCallbackActivity`, the one exported activity added for this (untrusted input): it acts only when `state` matches the single pending sign-in, held in memory for 10 minutes and used once; a wrong state is dropped without opening anything and leaves the real sign-in pending; `error=` shows "cancelled". The code is handed to the sign-in screen in memory and exchanged exactly like the WebView callback; our logs carry the outcome's kind only. Residual: Android's own activity-start log line for Chrome's redirect can include the redirect URI with the code; PKCE makes that code useless without the verifier, which never leaves our process, and it is redeemed within seconds. Spotify's web session stays signed in inside Chrome (sign out there if the unit is shared). Tests: `BrowserSignInTest`, `ManifestPolicyTest.exportedSurfaceIsMinimal`. |
| Car data, keys, calls, ACC from logcat | `logcat -v uid`: only lines written by the system uid (the stock launcher, `sharedUserId=android.uid.system`) count. Another app can log with the stock tags but not with that uid (`car/logcat/LogLine.kt` `LogOriginFilter`). Dropped lines are counted in diagnostics. |
| MCU ACC broadcasts (`com.unibroad.mcu.*`) | The receivers require `INTERNAL_SYSTEM_WINDOW` from the sender, a platform signature permission only the system uid holds. The trusted log lines carry the same events. |
| ZLink status broadcast | ZLink is a normal app, so anyone can send it. Only bounded string extras are read; its one effect (sending an unrequested CarPlay behind Home) happens at most once per 5 minutes. |
| Send to CLA relay | Strict validation (`system/sendtocar/`); never opens a URL; started routes rate limited (1 per 30 s, 5 per 10 min); replays rejected by id and by a time watermark. |
| Network | HTTPS only, system CAs only, cleartext refused (`res/xml/system_network_security_config.xml`). |
| Release logs | `Log.d/v` stripped by R8; remaining lines carry fixed strings and enum names only, never names, numbers, routes, SSIDs or the topic. |
| Deploy | `install.sh` verifies the signer, checks every privileged permission against the device's own protection levels, verifies the pushed files (SHA-1) before rebooting, and asks for a non-Wi-Fi recovery path before the first install over Wi-Fi adb. It checks the ntfy topic file before changing anything and provisions it after the install; `rollback.sh` deletes it explicitly and never backs it up. |

## Known, accepted exposures

- **The ntfy topic is readable by root and crosses the adb link once per provisioning.** Other apps can't read it any
  more (it is in our uid-owned, mode 600 private storage), but root can, and this unit's root adb is open on Wi-Fi
  (above). Provisioning sends it over adb, which is unencrypted over Wi-Fi: provision over USB or on a trusted
  network. Rotation needs no rebuild (`docs/SEND-TO-CAR.md` section 7).
- **Token storage** uses a Keystore AES-GCM wrapper instead of the literal `EncryptedSharedPreferences` that D4
  names; the security is equivalent, and against root neither protects the tokens. The owner was told and keeps the
  wrapper (2026-11-21, REQUIREMENTS D4).
- **READ_LOGS** gives CLA Home every app's log. The BT phonebook lines are parsed into memory to name callers; they are
  never stored or logged by us.

## Resolved

- **The ntfy topic was readable from the APK** (review finding 46): C6 used to compile it into `BuildConfig`, so any
  app on the unit could read it from the world-readable `/system/priv-app/ClaHome/ClaHome.apk`, and the R8 outputs
  held it. Resolved on 2026-11-21 by the owner's decision to provision it at deploy time instead (C6 "Secret"): the
  build no longer reads `~/.config/cla-home/ntfy_topic`, `BuildConfig.NTFY_TOPIC` is gone, and the release and debug
  APKs (every zip entry, decompressed) and `app/build/outputs/mapping/` were checked not to contain it. APKs and
  mapping folders built before this change still contain the topic: delete them (a clean build replaces them). None
  was ever installed on the unit; if one was installed or shared, rotate the topic (`docs/SEND-TO-CAR.md` section 7).

## Device recommendations for the owner (K8)

1. **Keep adb over the network off except during a deploy session.** On the unit (root shell over USB, or the
   current adb session at the end of a deploy):
   ```sh
   setprop service.adb.tcp.port -1; stop adbd; start adbd
   ```
   Turn it back on over USB when needed (`setprop service.adb.tcp.port 5678; stop adbd; start adbd`). If it must
   stay on, only join networks with client isolation.
2. **Install only APKs you built.** The platform key is public: a downloaded "system" APK signed with it gets the
   same powers as CLA Home and the stock launcher.
3. **Rotate the ntfy topic** (docs/SEND-TO-CAR.md section 7: a new file, then `deploy/provision-ntfy.sh`) if the unit
   was ever reachable over adb by someone else, or if an older build that had it in the APK was installed or shared.
4. **Keep a non-Wi-Fi way in** (USB adb or a UART shell). A system_server crash takes Wi-Fi with it, and with it the
   only network adb path.
5. **Update the Android System WebView** from the Play Store before the Spotify sign-in (K5): the sign-in refuses
   versions older than Chromium 80. Where the ROM's WebView can't be updated (the car's AOSP `com.android.webview`),
   install Google Chrome from the Play Store instead: the sign-in then runs in Chrome.
