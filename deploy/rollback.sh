#!/usr/bin/env bash
# Restores the stock launcher as HOME and removes CLA Home from /system. Human-supervised.
#
#   deploy/rollback.sh [--backup deploy/backups/<timestamp>] [--yes]
set -euo pipefail

export ANDROID_SERIAL="${ANDROID_SERIAL:-192.168.100.15:5678}"
BACKUP=""
ASSUME_YES=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --backup) BACKUP="$2"; shift 2 ;;
    --yes) ASSUME_YES=1; shift ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

sh_() { adb shell "$@"; }

adb connect "$ANDROID_SERIAL" >/dev/null || true
adb wait-for-device
if [[ $ASSUME_YES -ne 1 ]]; then
  read -r -p "Remove CLA Home from $ANDROID_SERIAL and restore the stock launcher? [y/N] " answer
  [[ "$answer" == "y" || "$answer" == "Y" ]] || exit 1
fi

echo "==> Stock launcher back as HOME"
sh_ cmd package set-home-activity com.touchus.benchilauncher/.Launcher

echo "==> Removing CLA Home"
adb root
adb wait-for-device
adb remount
sh_ rm -rf /system/priv-app/ClaHome
sh_ rm -f /system/etc/permissions/privapp-permissions-clahome.xml
sh_ rm -rf /data/data/app.clahome || true

if [[ -n "$BACKUP" && -f "$BACKUP/freeform.txt" ]]; then
  value="$(tr -d '\r' < "$BACKUP/freeform.txt")"
  if [[ "$value" == "null" || -z "$value" ]]; then
    sh_ settings delete global enable_freeform_support || true
  else
    sh_ settings put global enable_freeform_support "$value"
  fi
fi

echo "==> Rebooting"
adb reboot
echo "The stock launcher is HOME again after the boot."
