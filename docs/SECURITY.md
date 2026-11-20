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
- read the ntfy topic (it is in the APK, see below),
- read the stock launcher's log live: BT phonebook lines, caller numbers, GPS,
- inject input while driving,
- install any APK as a platform-signed system app (the key is public).

No app-side measure can stop root. The device recommendations below are what limits it.

## App-side measures (implemented)

| Asset / input | Protection |
| --- | --- |
| Secrets (Spotify client id, ntfy topic, platform key) | Never in git, logs or screenshots (secret-scanned at every merge). The key files are `@Internal` build inputs; the QR golden encodes a fake URL. |
| Spotify tokens | Keystore AES-256-GCM with AAD (`media/spotify/TokenStore.kt`); tamper signs out; `allowBackup=false`. |
| Spotify sign-in WebView | No JS bridge, no file/content access, HTTPS only. Top-level pages and main-frame requests (form POSTs included) only from Spotify's account hosts; frames only from Spotify and its captcha vendors; refuses a system WebView older than Chromium 80; the web session cookies are cleared however the screen is left. |
| Car data, keys, calls, ACC from logcat | `logcat -v uid`: only lines written by the system uid (the stock launcher, `sharedUserId=android.uid.system`) count. Another app can log with the stock tags but not with that uid (`car/logcat/LogLine.kt` `LogOriginFilter`). Dropped lines are counted in diagnostics. |
| MCU ACC broadcasts (`com.unibroad.mcu.*`) | The receivers require `INTERNAL_SYSTEM_WINDOW` from the sender, a platform signature permission only the system uid holds. The trusted log lines carry the same events. |
| ZLink status broadcast | ZLink is a normal app, so anyone can send it. Only bounded string extras are read; its one effect (sending an unrequested CarPlay behind Home) happens at most once per 5 minutes. |
| Send to CLA relay | Strict validation (`system/sendtocar/`); never opens a URL; started routes rate limited (1 per 30 s, 5 per 10 min); replays rejected by id and by a time watermark. |
| Network | HTTPS only, system CAs only, cleartext refused (`res/xml/system_network_security_config.xml`). |
| Release logs | `Log.d/v` stripped by R8; remaining lines carry fixed strings and enum names only, never names, numbers, routes, SSIDs or the topic. |
| Deploy | `install.sh` verifies the signer, checks every privileged permission against the device's own protection levels, verifies the pushed files (SHA-1) before rebooting, and asks for a non-Wi-Fi recovery path before the first install over Wi-Fi adb. |

## Known, accepted exposures

- **The ntfy topic is readable from the APK** (owner decision: REQUIREMENTS C6 compiles it into `BuildConfig`).
  `/system/priv-app/ClaHome/ClaHome.apk` is world-readable (0644), so any app on the unit, or anyone on its root adb,
  can extract the topic, send routes (never a URL) and read the destinations shared through ntfy.sh's 12 h cache. The
  alternative, provisioning the topic into private storage at deploy time, is an owner decision (open question in
  `docs/STATUS.md`). The R8 outputs in `app/build/outputs/mapping/release/` also contain it: treat that folder as
  secret.
- **Token storage** uses a Keystore AES-GCM wrapper instead of the literal `EncryptedSharedPreferences` that D4
  names; the security is equivalent, and against root neither protects the tokens (owner question in
  `docs/STATUS.md`).
- **READ_LOGS** gives CLA Home every app's log. The BT phonebook lines are parsed into memory to name callers; they are
  never stored or logged by us.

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
3. **Rotate the ntfy topic** (docs/SEND-TO-CAR.md section 7) if the unit was ever reachable over adb by someone else,
   or if an untrusted app was installed.
4. **Keep a non-Wi-Fi way in** (USB adb or a UART shell). A system_server crash takes Wi-Fi with it, and with it the
   only network adb path.
5. **Update the Android System WebView** from the Play Store before the Spotify sign-in (K5): the sign-in refuses
   versions older than Chromium 80.
