#!/usr/bin/env bash
# Installs CLA Home as a privileged, platform-signed system app and makes it the default HOME
# (docs/REQUIREMENTS.md H1, H6). HUMAN-SUPERVISED: read it first; run from anywhere with the car parked and the
# ignition on. Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/install.sh [options]
#
#   --apk PATH        APK to install (default app/build/outputs/apk/release/ClaHome-release.apk)
#   --dry-run         print every device change instead of making it (read-only checks still run)
#   --yes             don't ask for confirmation
#   --freeform        also enable freeform windows (Waze panel fallback 2; takes effect after the reboot)
#   --multidisplay    add the activities_on_secondary_displays feature if this ROM lacks it (needed by the
#                     embedded Waze panel, strategy 1). Our own XML in /system/etc/permissions; rollback removes it.
#   --unhide-zlink    leave ZLink (CarPlay) unhidden, so it can open by itself whenever the iPhone connects. Default:
#                     keep it hidden (the stock firmware's state); CLA Home unhides it only when CarPlay is tapped.
#   --no-reboot       stop before the reboot (permissions, listener and HOME then need a second run)
#
# What it does, in order (idempotent: a second run converges and skips what is already in place):
#   1. Checks: ANDROID_SERIAL set, the APK is signed with the AOSP test platform key (SHA-1 27196e38…), the device
#      is the rooted Android 9 unit, and every permission the APK requests that the DEVICE marks privileged is in
#      the privapp whitelist (a missing entry makes an enforcing system_server crash at every boot, and adb here
#      runs over Wi-Fi, which lives in system_server). Notes a /data update of CLA Home (from deploy/update.sh): this
#      unit keeps such an update active even over a newer /system copy, so step 5 installs this APK as the update too.
#      Over Wi-Fi adb it asks you to confirm a non-Wi-Fi recovery path.
#   2. Backs up to deploy/backups/<time>-install/: HOME, package states (disabled, ZLink hidden), every setting
#      it changes, the notification listeners, any previous CLA Home files, the stock launcher APK hash.
#   3. Pushes the APK to /system/priv-app/ClaHome/ and the privapp-permissions XML to /system/etc/permissions/, and
#      verifies both on the device (SHA-1) before anything else changes or the unit reboots.
#   4. Keeps ZLink (CarPlay) hidden (pm hide, as the stock firmware ships it; --unhide-zlink to unhide it instead):
#      CLA Home's CarPlay tile unhides it on a tap and hides it again at standby and boot (REQUIREMENTS B12).
#      Optionally enables freeform / multi-display.
#   5. Reboots so the package manager scans the new privileged app. If a /data update of CLA Home is still the active
#      copy after the reboot (seen on the car: a 1028 update stayed active over a 1039 /system copy), installs this
#      same APK as the update the way deploy/update.sh does (adb install -r -d) and verifies the versionCode, the
#      SYSTEM, UPDATED_SYSTEM_APP and PRIVILEGED flags and the privileged grants. Then AOT-compiles it
#      (cmd package compile -m speed -f app.clahome; skipped when it is already compiled with speed), so the first
#      animations aren't interpreted (docs/MOTION.md). Undo: cmd package compile --reset (rollback.sh runs it).
#   6. Provisions the "Send to CLA" ntfy topic with deploy/provision-ntfy.sh: from ~/.config/cla-home/ntfy_topic into
#      CLA Home's device-protected storage, through adb's stdin or a mode-600 adb push, never on argv or printed (REQUIREMENTS C6; the topic is not in
#      the APK). No topic file: skipped with a warning (Send to CLA stays off). A malformed one stops the install at
#      step 1, before anything changes.
#   7. Grants the runtime permissions, notification access (next-turn chip), clears CLA Home's crash-loop safe mode
#      (app.clahome.CrashGuard) and sets CLA Home as HOME.
#   8. Keeps the stock services: never disables, hides or uninstalls com.touchus.benchilauncher (its MainService
#      runs the CAN/MCU link, radio and Bluetooth; CLA Home starts it at every boot). Verifies it is enabled.
# Undo: deploy/rollback.sh.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

APK="$REPO_DIR/app/build/outputs/apk/release/ClaHome-release.apk"
PRIVAPP_XML="$DEPLOY_DIR/privapp-permissions-clahome.xml"
MULTIDISPLAY_XML="$DEPLOY_DIR/clahome-multidisplay.xml"
FREEFORM=0
MULTIDISPLAY=0
UNHIDE_ZLINK=0
REBOOT=1

usage() { sed -n '2,47p' "$0"; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --apk) [[ $# -ge 2 ]] || die "--apk needs a path"; APK="$2"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --freeform) FREEFORM=1; shift ;;
    --multidisplay) MULTIDISPLAY=1; shift ;;
    --unhide-zlink) UNHIDE_ZLINK=1; shift ;;
    --no-reboot) REBOOT=0; shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 2 ;;
  esac
done

# ZLink's (CarPlay) `pm hide` state for user 0: true, false, or empty when unknown.
zlink_hidden_state() { q dumpsys package "$ZLINK_PKG" | grep -m1 -o 'hidden=[a-z]*' | cut -d= -f2 || true; }

RUNTIME_PERMISSIONS=(RECORD_AUDIO READ_PHONE_STATE ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION)

# ---------------------------------------------------------------------------------------------------------
step "1/8 Host checks"
require_serial
# Send to CLA topic: checked here, before anything changes. Only a status word is ever printed, never the value.
NTFY_STATUS="$(ntfy_topic_check "$NTFY_TOPIC_HOST")"
case "$NTFY_STATUS" in
  ok) info "Send to CLA topic file OK (value not shown); provisioned after the install" ;;
  missing) warn "No $NTFY_TOPIC_HOST: Send to CLA stays off. Create it (docs/SEND-TO-CAR.md section 1), then run deploy/provision-ntfy.sh." ;;
  *) die "$NTFY_TOPIC_HOST must hold 24-64 characters of A-Z a-z 0-9 _ - and at most one line ending (value not shown). Fix it, or move it away to install without Send to CLA." ;;
esac
[[ -f "$APK" ]] || die "APK not found: $APK (build it with: scripts/gradle-locked.sh assembleRelease)"
[[ -f "$PRIVAPP_XML" ]] || die "Missing $PRIVAPP_XML"
BUILD_TOOLS="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/34.0.0"
[[ -x "$BUILD_TOOLS/apksigner" ]] || die "apksigner not found in $BUILD_TOOLS (needed to verify the platform signature)"
signers="$("$BUILD_TOOLS/apksigner" verify --print-certs "$APK" | grep -i 'certificate SHA-1 digest' | awk '{print tolower($NF)}' | sort -u)"
[[ "$signers" == "$EXPECTED_SHA1" ]] || die "APK must be signed only by the platform key $EXPECTED_SHA1 (found: ${signers:-none})"
info "Signer OK (platform key)"
# Mandatory: without aapt2 the boot-loop guard below can't run.
[[ -x "$BUILD_TOOLS/aapt2" ]] || die "aapt2 not found in $BUILD_TOOLS (needed to check the privapp whitelist against the APK)"
requested="$("$BUILD_TOOLS/aapt2" dump permissions "$APK" | sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p" | sort -u)"
[[ -n "$requested" ]] || die "aapt2 found no permissions in $APK (unexpected; refusing to guess)"
APK_VC="$(apk_badging "$APK" versionCode)"
[[ "$APK_VC" =~ ^[0-9]+$ ]] || die "Could not read the APK's versionCode (aapt2 dump badging $APK)"
info "APK versionCode $APK_VC ($(apk_badging "$APK" versionName))"
whitelisted="$(sed -n 's/.*<permission name="\([^"]*\)".*/\1/p' "$PRIVAPP_XML" | sort -u)"
# The harmless direction: a stale entry grants nothing.
while IFS= read -r perm; do
  [[ -z "$perm" ]] && continue
  grep -qx "$perm" <<<"$requested" || warn "privapp XML lists $perm, which the APK doesn't request (stale entry, harmless)"
done <<<"$whitelisted"
APK_SHA1="$(host_sha1 "$APK")"

step "Connecting to $ANDROID_SERIAL"
connect_device
check_device

# The dangerous direction, decided by the DEVICE's own protection levels: every permission the APK requests that
# this ROM marks privileged must be whitelisted, whatever ro.control_privapp_permissions says today.
step "Privileged permissions (boot-loop guard)"
info "ro.control_privapp_permissions=$(q getprop ro.control_privapp_permissions | sed 's/^$/<unset>/')"
# From `dumpsys package permissions`, falling back to `pm list permissions -f` (common.sh: the latter crashes on this
# unit's ROM).
device_privileged="$(device_privileged_permissions)"
[[ -n "$device_privileged" ]] || die "Could not read protection levels from the device (dumpsys package permissions, pm list permissions -f); refusing to install blind"
missing_privileged=""
# What a /data update must hold granted=true after step 5 (pkg_verify_update).
PRIVILEGED_REQUESTED=""
while IFS= read -r perm; do
  [[ -z "$perm" ]] && continue
  grep -qx "$perm" <<<"$device_privileged" || continue
  PRIVILEGED_REQUESTED+="$perm"$'\n'
  grep -qx "$perm" <<<"$whitelisted" || missing_privileged+="$perm "
done <<<"$requested"
[[ -z "$missing_privileged" ]] ||
  die "The APK requests privileged permission(s) not in $PRIVAPP_XML: ${missing_privileged}(an enforcing ROM would boot-loop). Whitelist them and rebuild."
info "Every privileged permission the APK requests is whitelisted"

# A /data update (deploy/update.sh) of CLA Home. Stock Android 9 drops an update when /system gets a higher versionCode,
# but this unit doesn't (seen on the car: the 1028 update stayed active over a 1039 /system copy after the reboot). So
# with an update on the unit, step 5 installs this same APK as the update too, whatever the versionCodes.
step "Installed CLA Home (stale-update guard)"
INSTALLED_DUMP="$(our_package_dump || true)"
INSTALLED_STATE="$(pkg_state "$INSTALLED_DUMP")"
INSTALLED_VC="$(pkg_field "$(pkg_block "$INSTALLED_DUMP" "Packages:")" versionCode)"
DATA_UPDATE=0
case "$INSTALLED_STATE" in
  none) info "CLA Home is not installed yet" ;;
  system) info "CLA Home on /system, versionCode ${INSTALLED_VC:-?}" ;;
  *)
    DATA_UPDATE=1
    warn "The unit holds a /data copy of CLA Home (versionCode ${INSTALLED_VC:-?}; this APK is $APK_VC)."
    warn "This unit keeps a /data update active even over a newer /system copy, so the old build would keep running."
    info "After the reboot (step 5), this APK is installed as the update too (adb install -r -d, as deploy/update.sh"
    info "does) and its versionCode, flags and privileged grants are verified."
    ;;
esac

if [[ "$ANDROID_SERIAL" == *:* && $DRY_RUN -eq 0 ]]; then
  warn "adb runs over Wi-Fi. If system_server ever fails to boot, Wi-Fi (and this adb) go with it."
  warn "Before installing, make sure you have a non-Wi-Fi way in: USB adb (cable + adbd on USB) or a UART shell."
  confirm "Type 'recovery-ok' once a non-Wi-Fi recovery path is confirmed:" "recovery-ok"
fi

if [[ $DRY_RUN -eq 1 ]]; then info "DRY RUN: nothing on the device will change"; fi
confirm "Install CLA Home on $ANDROID_SERIAL and make it the default HOME? [y/N]"

# ---------------------------------------------------------------------------------------------------------
step "2/8 Backing up the current state"
BACKUP="$(new_backup_dir install)"
info "Backup folder: $BACKUP"
backup_put "$BACKUP" serial "$ANDROID_SERIAL"
backup_put "$BACKUP" fingerprint "$(q getprop ro.build.fingerprint)"
backup_put "$BACKUP" home "$(current_home)"
backup_put "$BACKUP" freeform "$(q settings get global enable_freeform_support)"
backup_put "$BACKUP" screen_off_timeout "$(q settings get system screen_off_timeout)"
backup_put "$BACKUP" stay_on_while_plugged_in "$(q settings get global stay_on_while_plugged_in)"
backup_put "$BACKUP" notification_listeners "$(q settings get secure enabled_notification_listeners)"
ZLINK_HIDDEN_BEFORE="$(zlink_hidden_state)"
backup_put "$BACKUP" zlink_hidden "$ZLINK_HIDDEN_BEFORE"
backup_put "$BACKUP" multidisplay_feature "$(q pm list features | grep -c 'android.software.activities_on_secondary_displays' || true)"
backup_put "$BACKUP" stock_launcher_apk_sha1 "$(q "sha1sum /system/app/BenzLauncher/*.apk" | awk '{print $1}' | head -n 1)"
if [[ $DRY_RUN -eq 0 ]]; then
  q pm list packages -d > "$BACKUP/disabled-packages.txt"
  q pm list packages -u > "$BACKUP/all-packages.txt"
  q dumpsys package "$OUR_PKG" > "$BACKUP/clahome-package.txt" || true
fi
backup_file "$BACKUP" "$PRIVAPP_APK"
backup_file "$BACKUP" "$PRIVAPP_XML_DEVICE"
backup_file "$BACKUP" "$MULTIDISPLAY_XML_DEVICE"

# ---------------------------------------------------------------------------------------------------------
step "3/8 Pushing the APK and the privapp whitelist to /system"
need_reboot=0
if [[ "$(device_sha1 "$PRIVAPP_APK")" == "$APK_SHA1" ]]; then
  info "APK already up to date"
else
  remount_system
  mut "mkdir -p $PRIVAPP_DIR"
  run adb push "$APK" "$PRIVAPP_APK"
  # adb over TCP is unencrypted and Wi-Fi drops happen: never reboot into bytes we didn't verify.
  if [[ $DRY_RUN -eq 0 && "$(device_sha1 "$PRIVAPP_APK")" != "$APK_SHA1" ]]; then
    mut "rm -f $PRIVAPP_APK"
    die "The APK on the device doesn't match $APK (interrupted or altered push); removed it. Run again (USB adb preferred)."
  fi
  need_reboot=1
fi
if [[ "$(device_sha1 "$PRIVAPP_XML_DEVICE")" == "$(host_sha1 "$PRIVAPP_XML")" ]]; then
  info "privapp whitelist already up to date"
else
  remount_system
  run adb push "$PRIVAPP_XML" "$PRIVAPP_XML_DEVICE"
  if [[ $DRY_RUN -eq 0 && "$(device_sha1 "$PRIVAPP_XML_DEVICE")" != "$(host_sha1 "$PRIVAPP_XML")" ]]; then
    die "The privapp whitelist on the device doesn't match $PRIVAPP_XML (interrupted push). Do NOT reboot; run again."
  fi
  need_reboot=1
fi
if [[ $MULTIDISPLAY -eq 1 ]]; then
  if q pm list features | grep -q 'android.software.activities_on_secondary_displays'; then
    info "Multi-display feature already declared by the ROM; nothing to add"
  else
    remount_system
    run adb push "$MULTIDISPLAY_XML" "$MULTIDISPLAY_XML_DEVICE"
    mut "chown root:root $MULTIDISPLAY_XML_DEVICE && chmod 644 $MULTIDISPLAY_XML_DEVICE"
    need_reboot=1
  fi
elif ! q pm list features | grep -q 'android.software.activities_on_secondary_displays'; then
  warn "This ROM lacks android.software.activities_on_secondary_displays: the embedded Waze panel will fall back."
  warn "Re-run with --multidisplay to add it (or --freeform for the window fallback)."
fi
if [[ $need_reboot -eq 1 ]]; then
  mut "chown -R root:root $PRIVAPP_DIR $PRIVAPP_XML_DEVICE && chmod 755 $PRIVAPP_DIR && chmod 644 $PRIVAPP_APK $PRIVAPP_XML_DEVICE"
  mut "restorecon -R $PRIVAPP_DIR $PRIVAPP_XML_DEVICE 2>/dev/null || true"
fi

# ---------------------------------------------------------------------------------------------------------
step "4/8 ZLink and window settings"
if ! q pm list packages -u | grep -qx "package:$ZLINK_PKG"; then
  warn "$ZLINK_PKG is not installed; CarPlay stays unavailable"
elif [[ $UNHIDE_ZLINK -eq 1 ]]; then
  warn "--unhide-zlink: ZLink stays visible and may open CarPlay by itself whenever the iPhone connects"
  mut "pm unhide $ZLINK_PKG"
elif [[ "$ZLINK_HIDDEN_BEFORE" == "true" ]]; then
  info "ZLink (CarPlay) already hidden; CLA Home unhides it when CarPlay is tapped"
else
  # Reversible: deploy/rollback.sh restores the state recorded in the backup (zlink_hidden).
  mut "pm hide $ZLINK_PKG"
  info "ZLink (CarPlay) hidden; CLA Home unhides it when CarPlay is tapped"
fi
if [[ $FREEFORM -eq 1 && "$(q settings get global enable_freeform_support)" != "1" ]]; then
  mut "settings put global enable_freeform_support 1"
  need_reboot=1
fi

# Keep the stock services: CLA Home depends on the stock launcher's MainService.
if q pm list packages -d | grep -qx "package:$STOCK_PKG"; then
  die "$STOCK_PKG is DISABLED. Re-enable it first (pm enable $STOCK_PKG); CLA Home needs its MainService."
fi
info "Stock launcher present and enabled (left untouched)"

# ---------------------------------------------------------------------------------------------------------
step "5/8 Reboot"
if [[ $need_reboot -eq 1 && $REBOOT -eq 1 ]]; then
  run adb reboot
  wait_boot
elif [[ $need_reboot -eq 1 ]]; then
  info "--no-reboot: reboot the unit and run this script again to finish"
  exit 0
else
  info "Nothing new on /system; no reboot needed"
fi

# The active copy after the reboot: the /system one, or a /data update that this unit kept over it (step 1).
installed_update=0
if [[ $DRY_RUN -eq 1 ]]; then
  if [[ $DATA_UPDATE -eq 1 ]]; then
    info "[dry-run] the /data update stays active over the /system copy: install this APK as the update"
    install_system_update "$APK"
    info "[dry-run] check versionCode $APK_VC; SYSTEM, UPDATED_SYSTEM_APP and PRIVILEGED; granted=true for:"
    while IFS= read -r perm; do [[ -n "$perm" ]] && info "  $perm"; done <<<"$PRIVILEGED_REQUESTED"
    installed_update=1
  fi
else
  ACTIVE_PATH="$(our_active_path || true)"
  [[ -n "$ACTIVE_PATH" ]] || die "$OUR_PKG is not installed after the reboot (check logcat for PackageManager)"
  if [[ "$ACTIVE_PATH" == "$PRIVAPP_DIR/"* ]]; then
    info "Active: the /system copy ($ACTIVE_PATH)"
    q dumpsys package "$OUR_PKG" | grep -q 'PRIVILEGED' || warn "$OUR_PKG is not flagged PRIVILEGED; privileged permissions will be missing"
  else
    ACTIVE_VC="$(pkg_field "$(pkg_block "$(our_package_dump || true)" "Packages:")" versionCode)"
    if [[ "$(device_sha1 "$ACTIVE_PATH")" == "$APK_SHA1" ]]; then
      info "Active: a /data update that is already this APK ($ACTIVE_PATH)"
    else
      warn "A /data update (versionCode ${ACTIVE_VC:-?}) is still the active CLA Home over the /system copy ($ACTIVE_PATH)."
      info "Installing this APK as the update (adb install -r -d)"
      if ! failure="$(install_system_update "$APK")"; then
        die "adb install failed: ${failure}. The /system copy is in place but the old /data update still runs; run this script again."
      fi
      info "Installed"
      installed_update=1
    fi
    if ! problems="$(pkg_verify_update "$(our_package_dump || true)" "$APK_VC" "$PRIVILEGED_REQUESTED")"; then
      while IFS= read -r p; do warn "$p"; done <<<"$problems"
      die "CLA Home's /data update is not this build as a privileged system app (see above). Check: adb shell dumpsys package $OUR_PKG"
    fi
    info "versionCode $APK_VC, SYSTEM + UPDATED_SYSTEM_APP + PRIVILEGED, privileged permissions granted"
  fi
fi
# AOT compile once the package is scanned (a new APK, or one not compiled with speed yet).
if [[ $need_reboot -eq 1 || $installed_update -eq 1 ]] || ! q dumpsys package "$OUR_PKG" | grep -qF 'status=speed]'; then
  info "AOT compile: cmd package compile -m speed -f $OUR_PKG (takes up to a minute)"
  aot_compile
else
  info "Already AOT-compiled (speed)"
fi

# ---------------------------------------------------------------------------------------------------------
step "6/8 Send to CLA topic"
NTFY_RESULT="off (no topic file)"
if [[ "$NTFY_STATUS" == "ok" ]]; then
  # Restarts CLA Home when it writes, so the relay reads the topic; step 7 then brings HOME up again.
  ntfy_args=(--yes)
  if [[ $DRY_RUN -eq 1 ]]; then ntfy_args+=(--dry-run); fi
  if bash "$DEPLOY_DIR/provision-ntfy.sh" "${ntfy_args[@]}"; then
    if [[ $DRY_RUN -eq 1 ]]; then NTFY_RESULT="would be provisioned (dry run)"; else NTFY_RESULT="provisioned"; fi
  else
    # The install itself is done; only this optional feature is missing.
    NTFY_RESULT="FAILED (run deploy/provision-ntfy.sh again)"
    warn "Provisioning the Send to CLA topic failed; Send to CLA stays off. Run: ANDROID_SERIAL=$ANDROID_SERIAL deploy/provision-ntfy.sh"
  fi
else
  info "Skipped: no topic file on this Mac"
fi

# ---------------------------------------------------------------------------------------------------------
step "7/8 Permissions, notification access, HOME"
for p in "${RUNTIME_PERMISSIONS[@]}"; do
  mut "pm grant $OUR_PKG android.permission.$p"
done
# SIM data usage (H9) normally comes from READ_NETWORK_USAGE_HISTORY via the privapp whitelist. If the platform
# didn't grant it, the usage-stats app-op is the documented fallback for NetworkStatsManager device summaries.
if [[ $DRY_RUN -eq 0 ]] && ! q dumpsys package "$OUR_PKG" | grep -q 'android.permission.READ_NETWORK_USAGE_HISTORY: granted=true'; then
  warn "READ_NETWORK_USAGE_HISTORY not granted; allowing the GET_USAGE_STATS app-op instead"
  mut "appops set $OUR_PKG GET_USAGE_STATS allow"
fi
mut "cmd notification allow_listener $LISTENER"
# A new build gets a clean start: drop the crash-loop safe-mode record (device-protected storage, timestamps only).
mut "rm -f /data/user_de/0/$OUR_PKG/files/crash_guard"
if [[ "$(current_home)" == "$OUR_HOME" ]]; then
  info "CLA Home is already the default HOME"
else
  mut "cmd package set-home-activity $OUR_HOME"
fi
mut "am start -a android.intent.action.MAIN -c android.intent.category.HOME"

# ---------------------------------------------------------------------------------------------------------
step "8/8 Verify"
if [[ $DRY_RUN -eq 0 ]]; then
  [[ "$(current_home)" == "$OUR_HOME" ]] || die "HOME is '$(current_home)', expected $OUR_HOME"
  q settings get secure enabled_notification_listeners | grep -q "$OUR_PKG" || warn "Notification listener not enabled (next-turn chip off)"
  if [[ $UNHIDE_ZLINK -eq 0 ]] && ! q dumpsys package "$OUR_PKG" | grep -q 'android.permission.MANAGE_USERS: granted=true'; then
    warn "MANAGE_USERS not granted: the CarPlay tile can't unhide ZLink. Check the privapp whitelist, or re-run with --unhide-zlink."
  fi
  [[ "$(q "sha1sum /system/app/BenzLauncher/*.apk" | awk '{print $1}' | head -n 1)" == "$(backup_get "$BACKUP" stock_launcher_apk_sha1)" ]] ||
    warn "The stock launcher APK hash changed (this script never touches it; investigate)"
fi
info "Done. Backup: $BACKUP"
info "Send to CLA topic: $NTFY_RESULT"
info "Check Apps > Settings > About and diagnostics: 'Car data (logcat) ok', a CAN box version, the Waze strategy."
info "Undo: ANDROID_SERIAL=$ANDROID_SERIAL deploy/rollback.sh --backup $BACKUP"
