# CLA Home: permissions

One line per permission in `app/src/main/AndroidManifest.xml`. Protection levels were checked against the AOSP 9 (`pie-release`) framework manifest.
The app is platform-signed and installed in `/system/priv-app/ClaHome/`. It does **not** use `sharedUserId` (least privilege: it never runs as `android.uid.system`).

| Permission | Level (AOSP 9) | Why we need it |
| --- | --- | --- |
| `READ_LOGS` | signature\|privileged | The car data source: read the stock launcher's logcat (raw CAN frames, decoded callbacks, BT module traffic, wheel/knob keys). |
| `MEDIA_CONTENT_CONTROL` | signature\|privileged | `MediaSessionManager.getActiveSessions(null)`: now playing and transport control for Spotify and YT Music. |
| `ACTIVITY_EMBEDDING` | signature\|privileged | Probably redundant on Android 9 (security review 2026-11-21): AOSP pie's `isCallerAllowedToLaunchOnDisplay` already allows a caller holding `INTERNAL_SYSTEM_WINDOW`, and `ACTIVITY_EMBEDDING` is only consulted for activities with `allowEmbedded`, which Waze doesn't set. Kept until the embedded panel is seen working without it on the unit (DEVICE-VERIFY), then removed from the manifest, the privapp XML and `ManifestPolicyTest`. |
| `MANAGE_ACTIVITY_STACKS` | signature\|privileged | `ActivityView.initVirtualDisplay` registers a TaskStackListener, which needs it. CLA Home also registers its own task-stack listener (`IActivityManager.registerTaskStackListener`, the Waze stay guard) to keep Waze in the panel. We also read the activity stacks with it (`IActivityManager.getAllStackInfos` / `getFocusedStackInfo`): to check that Waze really landed in the panel, to bring it back after full screen, and to see which app is in front for the parked-only guard (A12). The freeform launch path doesn't check it. |
| `MANAGE_USERS` | signature\|privileged | CarPlay on demand (B12): `PackageManager.setApplicationHiddenSettingAsUser` / `getApplicationHiddenSettingAsUser` (hidden API, reflection) to unhide ZLink when the CarPlay tile is tapped and hide it again at standby and boot. Only ever for `com.zjinnova.zlink`, only for our own user. |
| `MODIFY_PHONE_STATE` | signature\|privileged | Home quick controls: mobile data on/off (`TelephonyManager.setDataEnabled`). Nothing else. |
| `READ_NETWORK_USAGE_HISTORY` | signature\|privileged | SIM data used this month (REQUIREMENTS H9): `NetworkStatsManager.querySummaryForDevice` over the mobile networks (device summary only, no per-app data). |
| `CHANGE_WIFI_STATE` | normal | Home quick controls: Wi-Fi on/off (`WifiManager.setWifiEnabled`). |
| `INJECT_EVENTS` | signature | Needed by `ActivityView` itself (`InputManager.createInputForwarder` forwards touches into the embedded Waze display). No app code injects events. |
| `INTERNAL_SYSTEM_WINDOW` | signature | Launch activities onto our own virtual display (`ActivityView`). Also the permission the MCU broadcast receivers require from their sender (only the system uid holds it). |
| `SYSTEM_ALERT_WINDOW` | signature\|appop (granted by the platform certificate; not privileged, no whitelist entry) | `OutsideOverlayWindow`: the safety banner (G1.2) and the volume pill (B8) over Waze / CarPlay full screen, in a not-focusable, not-touchable `TYPE_APPLICATION_OVERLAY` window sized to the element. |
| `RECORD_AUDIO` | dangerous | `android.media.audiofx.Visualizer` on the global output mix (session 0) for the music bars. |
| `MODIFY_AUDIO_SETTINGS` | normal | Required by `Visualizer` alongside `RECORD_AUDIO`. |
| `INTERNET` | normal | Spotify Web API (handoff, auth, the music card's Recent and Playlists lists, cover images and play on the car; scopes and caches in docs/SECURITY.md), Open-Meteo weather and the ntfy.sh "Send to CLA" subscription. HTTPS only (network security config: no cleartext, system CAs only). |
| `ACCESS_NETWORK_STATE` | normal | Connectivity status row (SIM / Wi-Fi / Hotspot / Offline) and "network is up" trigger for the Spotify handoff. |
| `ACCESS_WIFI_STATE` | normal | Wi-Fi signal bars and telling home Wi-Fi from the iPhone hotspot. |
| `READ_PHONE_STATE` | dangerous | `TelephonyManager.getDataNetworkType()` for the "SIM 4G" label, and the SIM's subscriber id to scope the data-usage query to this SIM (never stored or logged). Calls come from the stock BT module, not telephony. |
| `ACCESS_FINE_LOCATION` | dangerous | GPS speed, fused with CAN speed for "moving" (H3): it takes over when CAN data is stale or keeps reading 0 while GPS reports movement. |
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

Exported components in the merged manifest: `HomeActivity` (HOME), `StockEventsReceiver` (MCU ACC on/off; the sender
must hold `INTERNAL_SYSTEM_WINDOW`, which only the system uid, i.e. the stock launcher, has), `ZlinkEventsReceiver`
(ZLink status; untrusted input, see the manifest comment) and AndroidX `ProfileInstallReceiver` (protected by
`android.permission.DUMP`, so only shell/system can reach it).

## Deploy-time steps these imply (all done by `deploy/install.sh`)

- Install `deploy/privapp-permissions-clahome.xml` to `/system/etc/permissions/`. It whitelists exactly the six
  signature|privileged permissions above. On an enforcing Android 9 a privileged permission without a whitelist entry
  makes system_server throw at every boot, and adb on this unit runs over Wi-Fi, which lives in system_server. Two
  guards cover that direction:
  - `ManifestPolicyTest` parses the **merged** debug (and, once built, release) manifests: every permission must be
    classified, and every privileged one whitelisted, or the tests fail. A library that adds a permission can't
    ship unreviewed.
  - `install.sh` (aapt2 is mandatory) reads the protection level of every permission the APK requests **from the
    device** (`pm list permissions -f`) and refuses to install if one the device marks privileged isn't whitelisted,
    whatever `ro.control_privapp_permissions` says (it prints that property). Stale whitelist entries only warn.
    It also verifies the pushed APK and XML on the device (SHA-1) before rebooting.
- Grant the dangerous permissions once: `pm grant app.clahome android.permission.RECORD_AUDIO`, and the same for
  `READ_PHONE_STATE`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`.
- Notification access for the next-turn chip: `cmd notification allow_listener app.clahome/app.clahome.system.WazeNotificationListener`.
- Fallback only, if the platform didn't grant `READ_NETWORK_USAGE_HISTORY`: `appops set app.clahome GET_USAGE_STATS allow`
  (NetworkStatsService accepts either for a device summary). `install.sh` checks and applies it only when needed.
- Embedded Waze (ActivityView) needs the `android.software.activities_on_secondary_displays` feature;
  `install.sh` checks it and adds `deploy/clahome-multidisplay.xml` with `--multidisplay` if the ROM lacks it.
- Optional, for the freeform Waze fallback only: `settings put global enable_freeform_support 1` (`--freeform`;
  takes effect after a reboot).
- Keep ZLink (CarPlay) hidden: `pm hide com.zjinnova.zlink` when it isn't (the stock firmware ships it hidden; CLA Home
  unhides it on a tap). `--unhide-zlink` leaves it visible instead. `rollback.sh` restores the state the install backup
  recorded (`zlink_hidden`).

## Network security

`res/xml/system_network_security_config.xml`: cleartext refused for every host, only the system CA store
trusted (no user CAs). `android:usesCleartextTraffic="false"` stays as a second guard. Hosts: `ntfy.sh`,
`api.open-meteo.com`, `api.spotify.com`, `accounts.spotify.com`.

## Considered and not requested

| Permission | Why not |
| --- | --- |
| `WAKE_LOCK` | The screen stays on through the window flag (no permission). Nothing must keep the CPU awake after ACC off; standby should pause us. |
| `WRITE_SETTINGS` / `WRITE_SECURE_SETTINGS` | Brightness goes through the stock settings for now; notification access and freeform support are set once at deploy time. File a request if a builder needs them at runtime. |
| `PACKAGE_USAGE_STATS` | Broader than needed (all apps' usage). `READ_NETWORK_USAGE_HISTORY` covers the data-usage summary; the app-op is only a deploy-time fallback. |
| `START_ANY_ACTIVITY` | Not needed: the stock `Launcher` activity CLA Home brings to the front is exported (HOME/LAUNCHER filter). |
| `sharedUserId=android.uid.system` | Not needed: everything above is available to a platform-signed priv-app with its own uid. |
| `REAL_GET_TASKS` | Privileged (another whitelist entry). The parked-only guard reads the focused stack with `MANAGE_ACTIVITY_STACKS`, which the Waze panel already needs. |
| `SET_PREFERRED_APPLICATIONS` | The crash-loop guard clears only our own HOME preference (`clearPackagePreferredActivities(self)`), which needs no permission. |
