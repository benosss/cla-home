# CLA Home: permissions

One line per permission in `app/src/main/AndroidManifest.xml`. Protection levels were checked against the AOSP 9 (`pie-release`) framework manifest.
The app is platform-signed and installed in `/system/priv-app/ClaHome/`. It does **not** use `sharedUserId` (least privilege: it never runs as `android.uid.system`).

| Permission | Level (AOSP 9) | Why we need it |
| --- | --- | --- |
| `READ_LOGS` | signature\|privileged | The car data source: read the stock launcher's logcat (raw CAN frames, decoded callbacks, BT module traffic, wheel/knob keys). |
| `MEDIA_CONTENT_CONTROL` | signature\|privileged | `MediaSessionManager.getActiveSessions(null)`: now playing and transport control for Spotify and YT Music. |
| `ACTIVITY_EMBEDDING` | signature\|privileged | Waze panel: launch Waze (no `allowEmbedded`) into the virtual display of our `ActivityView`. |
| `MANAGE_ACTIVITY_STACKS` | signature\|privileged | Waze freeform fallback: put the Waze task in freeform mode and resize/move it to the panel bounds. |
| `INJECT_EVENTS` | signature | Waze panel: forward/inject input into the embedded Waze display where `ActivityView` doesn't do it for us. |
| `INTERNAL_SYSTEM_WINDOW` | signature | Waze panel: launch activities onto our private virtual display (`ActivityView`). |
| `RECORD_AUDIO` | dangerous | `android.media.audiofx.Visualizer` on the global output mix (session 0) for the music bars. |
| `MODIFY_AUDIO_SETTINGS` | normal | Required by `Visualizer` alongside `RECORD_AUDIO`. |
| `INTERNET` | normal | Spotify Web API (handoff, auth) and Open-Meteo weather. HTTPS only. |
| `ACCESS_NETWORK_STATE` | normal | Connectivity status row (SIM / Wi-Fi / Hotspot / Offline) and "network is up" trigger for the Spotify handoff. |
| `ACCESS_WIFI_STATE` | normal | Wi-Fi signal bars and telling home Wi-Fi from the iPhone hotspot. |
| `READ_PHONE_STATE` | dangerous | `TelephonyManager.getDataNetworkType()` for the "SIM 4G" label. Calls come from the stock BT module, not telephony. |
| `ACCESS_FINE_LOCATION` | dangerous | GPS speed as the fallback for "moving" when CAN speed is missing. |
| `ACCESS_COARSE_LOCATION` | dangerous | Location for the weather lookup; also required on Android 9 to read the Wi-Fi SSID (hotspot detection). |
| `RECEIVE_BOOT_COMPLETED` | normal | `BootReceiver`: start `CarCoreService` at every cold boot; it makes sure the stock launcher's `MainService` runs (by starting the stock `Launcher` activity once if the CAN log stays silent). |
| `FOREGROUND_SERVICE` | normal | `CarCoreService` runs in the foreground (required for `startForeground` at targetSdk 28). |
| `BLUETOOTH` | normal | Receive `ACTION_ACL_CONNECTED` to trigger the Spotify handoff when the iPhone connects over Android Bluetooth (e.g. wireless CarPlay). Remove if that trigger is dropped. |

Answering and hanging up calls needs no permission: `CallSource.answer()/hangUp()` send the stock BluetoothService's
unprotected `com.unibroad.voiceassistant.analyticCmd` broadcast (command 1015), package-targeted at the stock launcher.

## Added by libraries (merged manifest)

| Permission | Why |
| --- | --- |
| `app.clahome.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Declared by AndroidX Core (signature level, our own). `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` uses it on API < 33 so other apps can't reach our runtime receivers. |

Exported components in the merged manifest: `HomeActivity` (HOME), `StockEventsReceiver` (untrusted input, see the manifest comment) and AndroidX `ProfileInstallReceiver` (protected by `android.permission.DUMP`, so only shell/system can reach it).

## Deploy-time steps these imply (for `deploy/install.sh`)

- Install `deploy/privapp-permissions-clahome.xml` to `/system/etc/permissions/`. It whitelists exactly the four signature|privileged permissions above.
- Grant the dangerous permissions once: `pm grant app.clahome android.permission.RECORD_AUDIO`, and the same for `READ_PHONE_STATE`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`. (Alternatively, a `/system/etc/default-permissions/` file.)
- Optional, for the freeform Waze fallback only: `settings put global enable_freeform_support 1` (takes effect after a reboot).
- Notification access for the next-turn chip: `cmd notification allow_listener app.clahome/app.clahome.system.WazeNotificationListener`.

## Considered and not requested

| Permission | Why not |
| --- | --- |
| `WAKE_LOCK` | The screen stays on through the window flag (no permission). Nothing must keep the CPU awake after ACC off; standby should pause us. |
| `WRITE_SETTINGS` / `WRITE_SECURE_SETTINGS` | Brightness goes through the stock settings for now; notification access and freeform support are set once at deploy time. File a request if a builder needs them at runtime. |
| `sharedUserId=android.uid.system` | Not needed: everything above is available to a platform-signed priv-app with its own uid. |
| `REAL_GET_TASKS` | Was requested for the freeform fallback; the integrated build never queries other apps' tasks, so it was removed (least privilege). |
| `SYSTEM_ALERT_WINDOW` | Was requested for overlay windows above other apps; the integrated build draws everything in its own window, so it was removed. Re-add (manifest + this file) if alerts must show over full-screen apps. |
