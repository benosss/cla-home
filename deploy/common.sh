#!/usr/bin/env bash
# Shared helpers for the CLA Home deploy scripts. Sourced, never run directly.
#
# Conventions every script follows:
#   - set -euo pipefail; ANDROID_SERIAL must be set explicitly (another adb device is attached to the Mac).
#   - --dry-run prints every command that would change the device and runs only read-only queries.
#   - Everything a script changes is backed up first to deploy/backups/<timestamp>-<script>/.
#   - Idempotent: re-running converges on the same state.
#   - No secrets on screen or on a command line. Only ntfy_topic_check reads a secret (the Send-to-CLA topic in
#     ~/.config/cla-home/ntfy_topic), and it prints a status word, never the value. The topic reaches the unit
#     only through adb's stdin or a mode-600 adb push, never argv (deploy/provision-ntfy.sh).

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
# Send to CLA (docs/SEND-TO-CAR.md): the topic file on the Mac, and where the app reads it on the unit
# (NtfyTopicStore: the app's device-protected storage, readable right after a cold boot).
NTFY_TOPIC_HOST="$HOME/.config/cla-home/ntfy_topic"
NTFY_DATA_DIR_DEVICE="/data/user_de/0/$OUR_PKG"
NTFY_DIR_DEVICE="$NTFY_DATA_DIR_DEVICE/files"
NTFY_FILE_DEVICE="$NTFY_DIR_DEVICE/ntfy_topic"
NTFY_TMP_DEVICE="$NTFY_DIR_DEVICE/.ntfy_topic.tmp"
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

# Newest deploy/backups/*-<suffix> folder, or nothing. No backups folder at all is not an error (under pipefail a
# failing find would otherwise end the calling script silently).
latest_backup() {
  local suffix="$1"
  [[ -d "$DEPLOY_DIR/backups" ]] || return 0
  find "$DEPLOY_DIR/backups" -maxdepth 1 -type d -name "*-$suffix" 2>/dev/null | sort | tail -n 1
}

# /system read-write. adbd already runs as root on this unit; remount needs no reboot (SELinux permissive).
remount_system() {
  [[ $DRY_RUN -eq 1 ]] && { info "[dry-run] adb remount"; return 0; }
  # Only ask for root when adbd isn't root already. On this unit `adb root` restarts adbd even when it already runs as
  # root, which drops a Wi-Fi (TCP) connection for good: `adb wait-for-device` never returns for a TCP device that
  # isn't re-connected (seen on the car 2026-11-21). So reconnect instead of waiting.
  if [[ "$(q id -u)" != "0" ]]; then
    adb root >/dev/null 2>&1 || true
    sleep 2
  fi
  connect_device_retry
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

# Prints "ok", "missing" or "invalid" for the Send-to-CLA topic file $1 (default: NTFY_TOPIC_HOST). NEVER prints the
# topic, and never passes it to another program as an argument. Valid: 24-64 characters of [A-Za-z0-9_-] (the app's
# rule, NtfyProtocol.parseTopic), optionally followed by one line ending (LF or CRLF); nothing else in the file.
ntfy_topic_check() {
  local f="${1:-$NTFY_TOPIC_HOST}" size others content
  local LC_ALL=C
  if [[ ! -e "$f" ]]; then echo missing; return 0; fi
  if [[ ! -f "$f" || ! -r "$f" ]]; then echo invalid; return 0; fi
  size="$(LC_ALL=C wc -c < "$f" | tr -d ' ')"
  if ! [[ "$size" =~ ^[0-9]+$ ]] || ((size > 66)); then echo invalid; return 0; fi
  # Any byte outside the topic alphabet and CR/LF (NUL included, which bash would silently drop below). C locale
  # (exported to tr here), so ranges are plain ASCII and no byte is an "illegal sequence".
  others="$(LC_ALL=C tr -d 'A-Za-z0-9_\r\n-' < "$f" | LC_ALL=C wc -c | tr -d ' ')"
  if [[ "$others" != "0" ]]; then echo invalid; return 0; fi
  content="$(<"$f")"           # a bash builtin read: no process gets the value as an argument
  content="${content%$'\r'}"
  if [[ "$content" =~ ^[A-Za-z0-9_-]{24,64}$ ]] && ((size - ${#content} <= 2)); then
    echo ok
  else
    echo invalid
  fi
}

# ---------------------------------------------------------------------------------------------------------
# APK facts (host side). The build tools come from the Android SDK (ANDROID_HOME, default ~/Library/Android/sdk).
BUILD_TOOLS_VERSION="34.0.0"
build_tools() { echo "${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/$BUILD_TOOLS_VERSION"; }

# Every signer SHA-1 of an APK (lower case, one per line).
apk_signers() {
  "$(build_tools)/apksigner" verify --print-certs "$1" 2>/dev/null | grep -i 'certificate SHA-1 digest' | awk '{print tolower($NF)}' | sort -u
}

# Dies unless the APK is signed by the platform key only (and the tools to check it exist).
require_platform_signed() {
  local apk="$1" signers
  [[ -x "$(build_tools)/apksigner" ]] || die "apksigner not found in $(build_tools) (needed to verify the platform signature)"
  signers="$(apk_signers "$apk" || true)"
  [[ "$signers" == "$EXPECTED_SHA1" ]] || die "APK must be signed only by the platform key $EXPECTED_SHA1 (found: ${signers:-none}): $apk"
}

# One field of the APK's `aapt2 dump badging` package line: name, versionCode or versionName.
apk_badging() {
  "$(build_tools)/aapt2" dump badging "$1" 2>/dev/null | sed -n "/^package:/s/.* $2='\([^']*\)'.*/\1/p" | head -n 1
}

# The permissions the APK requests (aapt2), one per line.
apk_permissions() {
  "$(build_tools)/aapt2" dump permissions "$1" | sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p" | sort -u
}

# The permission names of a privapp-permissions XML (its text in $1), one per line.
privapp_names() { sed -n 's/.*<permission name="\([^"]*\)".*/\1/p' <<<"$1" | sort -u; }

# The permissions this DEVICE marks privileged, one per line (read-only). From `dumpsys package permissions` first:
# `pm list permissions -f` crashes on this unit's ROM partway through its output (NullPointerException in
# PackageManagerShellCommand.getResources for a permission whose package has no ApplicationInfo, com.autonavi.amapauto;
# seen on the car 2026-11-21), so it is only the fallback.
device_privileged_permissions() {
  local levels
  levels="$( { q dumpsys package permissions || true; } | awk '
    /^  Permission \[/ { name = $2; gsub(/[][]/, "", name); next }
    /^    .* prot=/ { if (name != "" && $0 ~ /prot=[^ ]*privileged/) print name; name = "" }' | sort -u)"
  if [[ -z "$levels" ]]; then
    levels="$( { q pm list permissions -f || true; } | awk '
      /^\+ permission:/ { name = substr($0, index($0, ":") + 1); next }
      /protectionLevel:/ { if (name != "" && $0 ~ /privileged/) print name; name = "" }' | sort -u)"
  fi
  [[ -z "$levels" ]] || printf '%s\n' "$levels"
}

# ---------------------------------------------------------------------------------------------------------
# Installed package facts, parsed from `dumpsys package app.clahome` text (so they are unit-tested on fixtures).
# Android 9 lists the active package under "Packages:" and, for an updated system app, the /system copy under
# "Hidden system packages:". Every top-level section header starts in column 0.

# The block of $OUR_PKG under section header $2 ("Packages:" or "Hidden system packages:") of dumpsys text $1.
pkg_block() {
  awk -v hdr="$2" -v pkg="Package [$OUR_PKG]" '
    /^[^ \t]/ { insec = ($0 == hdr); inpkg = 0; next }
    insec && /^  [^ ]/ { inpkg = (index($0, pkg) == 3) }
    insec && inpkg { print }' <<<"$1"
}

# First value of "<field>=" in a package block: versionCode=1025 minSdk=28 -> 1025.
pkg_field() { sed -n "s/^ *$2=\([^ ]*\).*/\1/p" <<<"$1" | head -n 1; }

# The flags inside "<pkgFlags|privateFlags>=[ A B C ]" of a package block, space separated.
pkg_flags() { sed -n "s/^ *$2=\[\(.*\)\].*/\1/p" <<<"$1" | head -n 1 | tr -s ' ' | sed 's/^ //; s/ $//'; }

# none | system | system+update | data, from dumpsys text $1.
pkg_state() {
  local active flags
  active="$(pkg_block "$1" "Packages:")"
  if [[ -z "$active" ]]; then echo none; return 0; fi
  flags=" $(pkg_flags "$active" pkgFlags) "
  if [[ "$flags" == *" UPDATED_SYSTEM_APP "* ]]; then
    echo system+update
  elif [[ "$flags" == *" SYSTEM "* ]]; then
    echo system
  else
    echo data
  fi
}

# Checks an update of the privileged system app took (dumpsys text $1): versionCode $2, the SYSTEM, UPDATED_SYSTEM_APP
# and PRIVILEGED flags, and every permission in $3 (newline separated) granted=true. Prints one line per problem;
# returns 1 if there is any.
pkg_verify_update() {
  local active vc flags pflags perm bad=0
  active="$(pkg_block "$1" "Packages:")"
  vc="$(pkg_field "$active" versionCode)"
  flags=" $(pkg_flags "$active" pkgFlags) "
  pflags=" $(pkg_flags "$active" privateFlags) "
  [[ "$vc" == "$2" ]] || { echo "versionCode is '${vc:-none}', expected $2"; bad=1; }
  [[ "$flags" == *" SYSTEM "* ]] || { echo "not flagged SYSTEM"; bad=1; }
  [[ "$flags" == *" UPDATED_SYSTEM_APP "* ]] || { echo "not flagged UPDATED_SYSTEM_APP (not an update of the /system app)"; bad=1; }
  [[ "$pflags" == *" PRIVILEGED "* ]] || { echo "not flagged PRIVILEGED"; bad=1; }
  while IFS= read -r perm; do
    [[ -z "$perm" ]] && continue
    grep -qE "^ +$perm: granted=true" <<<"$active" || { echo "$perm is not granted"; bad=1; }
  done <<<"$3"
  return "$bad"
}

# Installs APK $1 as an update of the privileged system app: `adb install -r -d` (replace; allow a downgrade, which
# ro.debuggable=1 permits on this unit). --dry-run only prints it. On failure prints adb's last line and returns 1.
install_system_update() {
  local out
  if [[ $DRY_RUN -eq 1 ]]; then
    printf '    [dry-run] %s\n' "adb install -r -d $1"
    return 0
  fi
  out="$(adb install -r -d "$1" 2>&1 | tr -d '\r' || true)"
  grep -q '^Success' <<<"$out" && return 0
  tail -n 1 <<<"$out"
  return 1
}

# The read-only dumpsys text of our package (empty if it isn't installed).
our_package_dump() { q dumpsys package "$OUR_PKG"; }

# Device paths of the active APK (`pm path`), first one.
our_active_path() { q pm path "$OUR_PKG" | sed -n 's/^package://p' | head -n 1; }

# AOT-compiles CLA Home fully (docs/MOTION.md, Performance): the first animations after an install or update are not
# interpreted or JIT-compiled. Undo: `cmd package compile --reset app.clahome` (deploy/rollback.sh runs it).
aot_compile() {
  if ! mut "cmd package compile -m speed -f $OUR_PKG"; then
    warn "AOT compile failed; CLA Home still runs (interpreted/JIT at first). Re-run: adb shell cmd package compile -m speed -f $OUR_PKG"
  fi
}

# The resumed activity line of `dumpsys activity activities` (read-only), e.g. "app.clahome/.HomeActivity".
resumed_activity() {
  q dumpsys activity activities | sed -n 's/.*mResumedActivity: ActivityRecord{[^ ]* [^ ]* \([^ ]*\) .*/\1/p' | head -n 1
}

# True if CarCoreService runs (read-only `dumpsys activity services app.clahome`).
core_service_running() { q dumpsys activity services "$OUR_PKG" | grep -q "$OUR_PKG/.system.CarCoreService"; }
