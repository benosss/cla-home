#!/usr/bin/env bash
# Shared helpers for the CLA Home deploy scripts. Sourced, never run directly.
#
# Conventions every script follows:
#   - set -euo pipefail; ANDROID_SERIAL must be set explicitly (another adb device is attached to the Mac).
#   - --dry-run prints every command that would change the device and runs only read-only queries.
#   - Everything a script changes is backed up first to deploy/backups/<timestamp>-<script>/.
#   - Idempotent: re-running converges on the same state.
#   - No secrets: nothing here reads ~/.config/cla-home.

# shellcheck disable=SC2034  # variables are used by the sourcing scripts

DRY_RUN=0
ASSUME_YES=0
STOCK_PKG="com.touchus.benchilauncher"
STOCK_HOME="com.touchus.benchilauncher/.Launcher"
OUR_PKG="app.clahome"
OUR_HOME="app.clahome/.HomeActivity"
ZLINK_PKG="com.zjinnova.zlink"
PRIVAPP_DIR="/system/priv-app/ClaHome"
PRIVAPP_APK="$PRIVAPP_DIR/ClaHome.apk"
PRIVAPP_XML_DEVICE="/system/etc/permissions/privapp-permissions-clahome.xml"
MULTIDISPLAY_XML_DEVICE="/system/etc/permissions/clahome-multidisplay.xml"
LISTENER="app.clahome/app.clahome.system.WazeNotificationListener"
EXPECTED_SHA1="27196e386b875e76adf700e7ea84e4c6eee33dfa"
DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$DEPLOY_DIR/.." && pwd)"

die() { echo "ERROR: $*" >&2; exit 1; }
warn() { echo "WARNING: $*" >&2; }
step() { printf '\n==> %s\n' "$*"; }
info() { printf '    %s\n' "$*"; }

# Runs a host command that changes the device (adb push/reboot/shell writes). Printed only in --dry-run.
run() {
  if [[ $DRY_RUN -eq 1 ]]; then
    printf '    [dry-run] %s\n' "$*"
  else
    "$@"
  fi
}

# Read-only device query; output with CR stripped. Never use it for anything that changes state.
q() { adb shell "$@" 2>/dev/null | tr -d '\r'; }

# Device shell command that changes state (goes through run, so --dry-run only prints it).
mut() { run adb shell "$@"; }

require_serial() {
  [[ -n "${ANDROID_SERIAL:-}" ]] || die "Set ANDROID_SERIAL explicitly (e.g. ANDROID_SERIAL=192.168.100.15:5678): another adb device is attached."
  export ANDROID_SERIAL
  command -v adb >/dev/null 2>&1 || die "adb not found on PATH"
}

connect_device() {
  if [[ "$ANDROID_SERIAL" == *:* ]]; then
    adb connect "$ANDROID_SERIAL" >/dev/null 2>&1 || true
  fi
  [[ "$(adb get-state 2>/dev/null || true)" == "device" ]] || die "$ANDROID_SERIAL is not reachable (adb get-state)"
}

# The Android 9 head unit, rooted, with the stock launcher present.
check_device() {
  local sdk uid
  sdk="$(q getprop ro.build.version.sdk)"
  [[ "$sdk" == "28" ]] || die "Expected the Android 9 head unit (SDK 28), got SDK '$sdk' on $ANDROID_SERIAL"
  uid="$(q id -u)"
  [[ "$uid" == "0" ]] || die "adbd on $ANDROID_SERIAL is not root (id -u = '$uid')"
  q pm path "$STOCK_PKG" | grep -q '^package:' || die "Stock launcher $STOCK_PKG not found: wrong device?"
  info "Device: $(q getprop ro.product.model) / $(q getprop ro.product.device), $(q getprop ro.build.fingerprint)"
}

confirm() {
  local prompt="$1" expected="${2:-y}" answer
  [[ $ASSUME_YES -eq 1 || $DRY_RUN -eq 1 ]] && return 0
  read -r -p "$prompt " answer
  [[ "$answer" == "$expected" || ( "$expected" == "y" && "$answer" == "Y" ) ]] || die "Aborted"
}

# Creates (or, in --dry-run, only names) deploy/backups/<timestamp>-<name>/ and prints its path.
new_backup_dir() {
  local dir
  dir="$DEPLOY_DIR/backups/$(date +%Y%m%d-%H%M%S)-$1"
  if [[ $DRY_RUN -eq 0 ]]; then mkdir -p "$dir"; fi
  echo "$dir"
}

# key=value line in the backup's state file (read back by the restore scripts with backup_get).
backup_put() {
  local dir="$1" key="$2" value="$3"
  [[ $DRY_RUN -eq 1 ]] && { info "[dry-run] backup $key=$value"; return 0; }
  printf '%s=%s\n' "$key" "$value" >> "$dir/state.env"
}

backup_get() {
  local dir="$1" key="$2"
  [[ -f "$dir/state.env" ]] || return 0
  grep -m1 "^$key=" "$dir/state.env" | cut -d= -f2- || true
}

# Pulls a device file into the backup if it exists. Records whether it existed.
backup_file() {
  local dir="$1" path="$2" name
  name="$(echo "$path" | tr '/' '_')"
  if [[ "$(q "[ -e '$path' ] && echo yes")" == "yes" ]]; then
    backup_put "$dir" "exists$name" "1"
    if [[ $DRY_RUN -eq 0 ]]; then adb pull "$path" "$dir/$name" >/dev/null; fi
    info "Backed up $path"
  else
    backup_put "$dir" "exists$name" "0"
  fi
}

latest_backup() {
  local suffix="$1"
  find "$DEPLOY_DIR/backups" -maxdepth 1 -type d -name "*-$suffix" 2>/dev/null | sort | tail -n 1
}

# /system read-write. adbd already runs as root on this unit; remount needs no reboot (SELinux permissive).
remount_system() {
  [[ $DRY_RUN -eq 1 ]] && { info "[dry-run] adb remount"; return 0; }
  adb root >/dev/null 2>&1 || true
  adb wait-for-device
  if ! adb remount >/dev/null 2>&1; then
    adb shell mount -o rw,remount /system >/dev/null 2>&1 || adb shell mount -o rw,remount / >/dev/null 2>&1 || true
  fi
  adb shell "touch /system/.clahome_rw && rm /system/.clahome_rw" >/dev/null 2>&1 ||
    die "/system is still read-only (dm-verity?). Nothing was changed on /system."
}

wait_boot() {
  [[ $DRY_RUN -eq 1 ]] && { info "[dry-run] wait for sys.boot_completed"; return 0; }
  local i
  sleep 5
  connect_device_retry
  for i in $(seq 1 90); do
    [[ "$(q getprop sys.boot_completed)" == "1" ]] && return 0
    sleep 2
  done
  die "The unit did not finish booting within 3 minutes"
}

connect_device_retry() {
  local i
  for i in $(seq 1 60); do
    if [[ "$ANDROID_SERIAL" == *:* ]]; then adb connect "$ANDROID_SERIAL" >/dev/null 2>&1 || true; fi
    [[ "$(adb get-state 2>/dev/null || true)" == "device" ]] && return 0
    sleep 2
  done
  die "$ANDROID_SERIAL did not come back after the reboot"
}

# The current HOME activity as "pkg/.Activity" (or the resolver).
current_home() {
  q cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1
}

# Device-side SHA-1 of a file, empty if missing.
device_sha1() { q "[ -f '$1' ] && sha1sum '$1'" | awk '{print $1}'; }

host_sha1() { shasum -a 1 "$1" | awk '{print $1}'; }
