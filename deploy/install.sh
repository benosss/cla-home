#!/usr/bin/env bash
# Installs CLA Home as a privileged, platform-signed system app and makes it the default HOME.
# Human-supervised: read it first, run it from the repo root with the car parked and ignition on.
#
#   deploy/install.sh [--apk PATH] [--freeform] [--unhide-zlink] [--yes]
#
# Never uninstalls or disables the stock launcher (com.touchus.benchilauncher): its MainService runs the
# CAN/MCU link, radio and Bluetooth. deploy/rollback.sh puts it back as HOME.
set -euo pipefail

export ANDROID_SERIAL="${ANDROID_SERIAL:-192.168.100.15:5678}" # another adb device is attached: always target the car
APK="app/build/outputs/apk/release/ClaHome-release.apk"
PRIVAPP_XML="deploy/privapp-permissions-clahome.xml"
EXPECTED_SHA1="27196e386b875e76adf700e7ea84e4c6eee33dfa"
FREEFORM=0
UNHIDE_ZLINK=0
ASSUME_YES=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --apk) APK="$2"; shift 2 ;;
    --freeform) FREEFORM=1; shift ;;
    --unhide-zlink) UNHIDE_ZLINK=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

die() { echo "ERROR: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }
sh_() { adb shell "$@"; }

[[ -f "$APK" ]] || die "APK not found: $APK (run ./gradlew assembleRelease)"
[[ -f "$PRIVAPP_XML" ]] || die "Missing $PRIVAPP_XML"

step "Checking the APK signer (must be the AOSP test platform key)"
APKSIGNER="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/34.0.0/apksigner"
if [[ -x "$APKSIGNER" ]]; then
  "$APKSIGNER" verify --print-certs "$APK" | grep -qi "SHA-1 digest: $EXPECTED_SHA1" || die "APK is not signed with the platform key"
else
  echo "apksigner not found; skipping the signer check"
fi

step "Connecting to $ANDROID_SERIAL"
adb connect "$ANDROID_SERIAL" >/dev/null || true
adb wait-for-device
[[ "$(sh_ getprop ro.build.version.sdk | tr -d '\r')" == "28" ]] || die "Not the Android 9 head unit"

if [[ $ASSUME_YES -ne 1 ]]; then
  read -r -p "Install CLA Home on $ANDROID_SERIAL and make it HOME? [y/N] " answer
  [[ "$answer" == "y" || "$answer" == "Y" ]] || exit 1
fi

step "Backing up the current state"
BACKUP="deploy/backups/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$BACKUP"
sh_ cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME > "$BACKUP/home-activity.txt" || true
sh_ pm list packages -d > "$BACKUP/disabled-packages.txt" || true
sh_ settings get global enable_freeform_support > "$BACKUP/freeform.txt" || true
if sh_ ls /system/priv-app/ClaHome/ClaHome.apk >/dev/null 2>&1; then
  adb pull /system/priv-app/ClaHome/ClaHome.apk "$BACKUP/ClaHome-previous.apk"
fi
if sh_ ls /system/etc/permissions/privapp-permissions-clahome.xml >/dev/null 2>&1; then
  adb pull /system/etc/permissions/privapp-permissions-clahome.xml "$BACKUP/"
fi
echo "Backup in $BACKUP"

step "Remounting /system read-write"
adb root
adb wait-for-device
adb remount

step "Pushing the APK and the privapp whitelist"
sh_ mkdir -p /system/priv-app/ClaHome
adb push "$APK" /system/priv-app/ClaHome/ClaHome.apk
adb push "$PRIVAPP_XML" /system/etc/permissions/privapp-permissions-clahome.xml
sh_ chown -R root:root /system/priv-app/ClaHome /system/etc/permissions/privapp-permissions-clahome.xml
sh_ chmod 755 /system/priv-app/ClaHome
sh_ chmod 644 /system/priv-app/ClaHome/ClaHome.apk /system/etc/permissions/privapp-permissions-clahome.xml

if [[ $FREEFORM -eq 1 ]]; then
  step "Enabling freeform windows (Waze panel fallback)"
  sh_ settings put global enable_freeform_support 1
fi
if [[ $UNHIDE_ZLINK -eq 1 ]]; then
  step "Unhiding ZLink (CarPlay)"
  sh_ pm unhide com.zjinnova.zlink
fi

step "Rebooting so the package manager scans the new system app"
adb reboot
adb wait-for-device
until [[ "$(sh_ getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do sleep 2; done

step "Granting runtime permissions and notification access"
for p in RECORD_AUDIO READ_PHONE_STATE ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do
  sh_ pm grant app.clahome "android.permission.$p"
done
sh_ cmd notification allow_listener app.clahome/app.clahome.system.WazeNotificationListener

step "Making CLA Home the default HOME"
sh_ cmd package set-home-activity app.clahome/.HomeActivity
sh_ am start -a android.intent.action.MAIN -c android.intent.category.HOME

step "Done"
echo "Check: Apps > Settings > About and diagnostics shows 'Car data (logcat) ok'."
echo "Undo with deploy/rollback.sh"
