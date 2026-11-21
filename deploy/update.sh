#!/usr/bin/env bash
# Quick re-deploy of a new CLA Home build, after deploy/install.sh has run once (docs/CAR-TEST.md "Fast iteration").
# HUMAN-SUPERVISED. No reboot, no /system remount: the new APK goes in as an UPDATE of the privileged system app
# (/data/app), which keeps its SYSTEM and PRIVILEGED status and its privapp whitelist. Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/update.sh [options]
#
#   --apk PATH       APK to install (default app/build/outputs/apk/release/ClaHome-release.apk)
#   --revert [DIR]   reinstall the APK saved by an earlier update (default: the newest deploy/backups/*-update)
#   --dry-run        print every device change instead of making it (read-only checks still run)
#   --yes            don't ask for confirmation
#
# What it does, in order:
#   1. Checks: ANDROID_SERIAL set; the APK is signed by the platform key only and is app.clahome; the unit is the
#      rooted Android 9 unit; /system/priv-app/ClaHome exists (else: run install.sh first); the privapp whitelist on
#      the unit is the repo's and covers every privileged permission the APK requests (else /system must change:
#      run install.sh).
#   2. Backs up the currently active APK (pulled from its `pm path`) and its versionCode to
#      deploy/backups/<time>-update/ (what --revert reinstalls).
#   3. `adb install -r -d` (replace, allow a downgrade: --revert, and ro.debuggable=1 on this unit).
#   4. Verifies with dumpsys package: the new versionCode; the SYSTEM, UPDATED_SYSTEM_APP and PRIVILEGED flags; every
#      privileged permission the APK requests granted=true.
#   5. AOT-compiles it (cmd package compile -m speed -f), so the first animations aren't interpreted.
#   6. Restarts cleanly: am force-stop, then HOME to the front (HomeActivity starts the app graph, which starts
#      CarCoreService: SystemModule.start). Confirms our HOME activity resumed and CarCoreService runs.
# This unit keeps a /data update active even over a newer /system copy, so install.sh, after its reboot, installs the
# same APK as the /data update too (adb install -r -d) and verifies it. The build's versionCode is 1000 + the git
# commit count, so later builds are higher.
# Undo: update.sh --revert (the previous APK), or deploy/rollback.sh (removes CLA Home).
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

APK="$REPO_DIR/app/build/outputs/apk/release/ClaHome-release.apk"
APK_SET=0
REVERT=0
REVERT_DIR=""

usage() { sed -n '2,29p' "$0"; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --apk) [[ $# -ge 2 ]] || die "--apk needs a path"; APK="$2"; APK_SET=1; shift 2 ;;
    --revert)
      REVERT=1
      if [[ $# -ge 2 && "$2" != --* ]]; then REVERT_DIR="$2"; shift; fi
      shift ;;
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 2 ;;
  esac
done

# ---------------------------------------------------------------------------------------------------------
step "1/6 Checks"
require_serial
if [[ $REVERT -eq 1 ]]; then
  [[ $APK_SET -eq 0 ]] || die "--revert and --apk don't go together"
  [[ -n "$REVERT_DIR" ]] || REVERT_DIR="$(latest_backup update)"
  [[ -n "$REVERT_DIR" ]] || die "No deploy/backups/*-update folder to revert to (update.sh makes one on every run)"
  [[ -f "$REVERT_DIR/state.env" && -f "$REVERT_DIR/active.apk" ]] || die "Not an update backup (no state.env/active.apk): $REVERT_DIR"
  APK="$REVERT_DIR/active.apk"
  info "Reverting to the APK saved in $REVERT_DIR (versionCode $(backup_get "$REVERT_DIR" version_code))"
fi
[[ -f "$APK" ]] || die "APK not found: $APK (build it with: scripts/gradle-locked.sh assembleRelease --console=plain)"
require_platform_signed "$APK"
info "Signer OK (platform key)"
[[ -x "$(build_tools)/aapt2" ]] || die "aapt2 not found in $(build_tools) (needed for the versionCode and the permission check)"
apk_name="$(apk_badging "$APK" name)"
[[ "$apk_name" == "$OUR_PKG" ]] || die "The APK is '$apk_name', not $OUR_PKG"
APK_VC="$(apk_badging "$APK" versionCode)"
[[ "$APK_VC" =~ ^[0-9]+$ ]] || die "Could not read the APK's versionCode (aapt2 dump badging)"
info "APK: $(apk_badging "$APK" versionName) (versionCode $APK_VC)"
APK_SHA1="$(host_sha1 "$APK")"

step "Connecting to $ANDROID_SERIAL"
connect_device
check_device

[[ "$(q "[ -d $PRIVAPP_DIR ] && echo yes" || true)" == "yes" ]] ||
  die "$PRIVAPP_DIR is not on the unit: CLA Home was never installed as a system app. Run deploy/install.sh first (once); update.sh only updates it."

# The whitelist lives on /system and update.sh never touches /system: it must already be the repo's, and cover every
# permission the APK requests that the device marks privileged (an update can't add whitelist entries).
device_xml="$(q "cat $PRIVAPP_XML_DEVICE" || true)"
[[ -n "$device_xml" ]] || die "No $PRIVAPP_XML_DEVICE on the unit: run deploy/install.sh (it pushes the whitelist)"
if [[ "$(privapp_names "$device_xml")" != "$(privapp_names "$(cat "$DEPLOY_DIR/privapp-permissions-clahome.xml")")" ]]; then
  die "The privapp whitelist on the unit differs from deploy/privapp-permissions-clahome.xml: /system files changed. Run deploy/install.sh instead."
fi
requested="$(apk_permissions "$APK")"
device_privileged="$(device_privileged_permissions)"
[[ -n "$device_privileged" ]] || die "Could not read protection levels from the device (dumpsys package permissions, pm list permissions -f); refusing to install blind"
whitelisted="$(privapp_names "$device_xml")"
PRIVILEGED_REQUESTED=""
missing=""
while IFS= read -r perm; do
  [[ -z "$perm" ]] && continue
  if grep -qx "$perm" <<<"$device_privileged"; then
    PRIVILEGED_REQUESTED+="$perm"$'\n'
    grep -qx "$perm" <<<"$whitelisted" || missing+="$perm "
  fi
done <<<"$requested"
[[ -z "$missing" ]] || die "The APK requests privileged permission(s) not whitelisted on the unit: ${missing}. Run deploy/install.sh (it updates the whitelist and reboots)."
info "privapp whitelist on the unit covers every privileged permission the APK requests"

DUMP="$(our_package_dump || true)"
STATE="$(pkg_state "$DUMP")"
ACTIVE_VC="$(pkg_field "$(pkg_block "$DUMP" "Packages:")" versionCode)"
SYSTEM_VC="$(pkg_field "$(pkg_block "$DUMP" "Hidden system packages:")" versionCode)"
[[ -n "$SYSTEM_VC" ]] || SYSTEM_VC="$ACTIVE_VC"
case "$STATE" in
  system) info "Installed: system copy only (versionCode $ACTIVE_VC)" ;;
  system+update) info "Installed: system copy ($SYSTEM_VC) + data update ($ACTIVE_VC)" ;;
  none) die "$OUR_PKG is not installed although $PRIVAPP_DIR exists (the unit hasn't rebooted since install.sh pushed it?). Finish deploy/install.sh first." ;;
  *) die "$OUR_PKG is installed as a plain /data app, not a system app. Run deploy/rollback.sh, then deploy/install.sh." ;;
esac
ACTIVE_PATH="$(our_active_path || true)"
if [[ -n "$ACTIVE_PATH" && "$(device_sha1 "$ACTIVE_PATH")" == "$APK_SHA1" ]]; then
  info "This exact APK is already the active one ($ACTIVE_PATH): nothing to install"
  exit 0
fi
if [[ "$ACTIVE_VC" =~ ^[0-9]+$ ]] && ((APK_VC < ACTIVE_VC)); then
  warn "versionCode $APK_VC is OLDER than the installed $ACTIVE_VC: this is a downgrade (allowed with -d because ro.debuggable=$(q getprop ro.debuggable))."
fi
if [[ "$SYSTEM_VC" =~ ^[0-9]+$ ]] && ((APK_VC < SYSTEM_VC)); then
  warn "versionCode $APK_VC is older than the /system copy ($SYSTEM_VC): Android drops such an update at the next boot and runs the /system copy."
fi

if [[ $DRY_RUN -eq 1 ]]; then info "DRY RUN: nothing on the device will change"; fi
confirm "Install versionCode $APK_VC over $ACTIVE_VC on $ANDROID_SERIAL and restart CLA Home? [y/N]"

# ---------------------------------------------------------------------------------------------------------
step "2/6 Backing up the active APK"
BACKUP="$(new_backup_dir update)"
info "Backup folder: $BACKUP"
backup_put "$BACKUP" serial "$ANDROID_SERIAL"
backup_put "$BACKUP" fingerprint "$(q getprop ro.build.fingerprint)"
backup_put "$BACKUP" state "$STATE"
backup_put "$BACKUP" active_path "$ACTIVE_PATH"
backup_put "$BACKUP" version_code "$ACTIVE_VC"
backup_put "$BACKUP" version_name "$(pkg_field "$(pkg_block "$DUMP" "Packages:")" versionName)"
backup_put "$BACKUP" system_version_code "$SYSTEM_VC"
backup_put "$BACKUP" new_version_code "$APK_VC"
[[ -n "$ACTIVE_PATH" ]] || die "Could not find the active APK (pm path $OUR_PKG); nothing was changed"
if [[ $DRY_RUN -eq 1 ]]; then
  info "[dry-run] adb pull $ACTIVE_PATH $BACKUP/active.apk"
else
  adb pull "$ACTIVE_PATH" "$BACKUP/active.apk" >/dev/null || die "Could not back up $ACTIVE_PATH; nothing was changed"
  [[ "$(host_sha1 "$BACKUP/active.apk")" == "$(device_sha1 "$ACTIVE_PATH")" ]] || die "The backup of $ACTIVE_PATH doesn't match the unit's copy; nothing was changed"
  printf '%s\n' "$DUMP" | grep -E 'versionCode|versionName|pkgFlags|privateFlags|codePath|granted=' > "$BACKUP/clahome-package.txt" || true
  info "Saved $ACTIVE_PATH (versionCode $ACTIVE_VC)"
fi

# ---------------------------------------------------------------------------------------------------------
step "3/6 Installing as an update of the system app (adb install -r -d)"
if [[ $DRY_RUN -eq 1 ]]; then
  printf '    [dry-run] %s\n' "adb install -r -d $APK"
else
  out="$(adb install -r -d "$APK" 2>&1 | tr -d '\r' || true)"
  if ! grep -q '^Success' <<<"$out"; then
    die "adb install failed: $(tail -n 1 <<<"$out"). The previous build is still installed (backup: $BACKUP)."
  fi
  info "Installed"
fi

# ---------------------------------------------------------------------------------------------------------
step "4/6 Verify (dumpsys package)"
if [[ $DRY_RUN -eq 1 ]]; then
  info "[dry-run] check versionCode $APK_VC; SYSTEM, UPDATED_SYSTEM_APP and PRIVILEGED; granted=true for:"
  while IFS= read -r perm; do [[ -n "$perm" ]] && info "  $perm"; done <<<"$PRIVILEGED_REQUESTED"
else
  if ! problems="$(pkg_verify_update "$(our_package_dump || true)" "$APK_VC" "$PRIVILEGED_REQUESTED")"; then
    while IFS= read -r p; do warn "$p"; done <<<"$problems"
    die "The update did not take as a privileged system app. Put the previous build back: ANDROID_SERIAL=$ANDROID_SERIAL deploy/update.sh --revert $BACKUP"
  fi
  info "versionCode $APK_VC, SYSTEM + UPDATED_SYSTEM_APP + PRIVILEGED, privileged permissions granted"
fi

# ---------------------------------------------------------------------------------------------------------
step "5/6 AOT compile (cmd package compile -m speed -f $OUR_PKG)"
aot_compile

# ---------------------------------------------------------------------------------------------------------
step "6/6 Restart"
mut "am force-stop $OUR_PKG"
if [[ "$(current_home || true)" == "$OUR_HOME" ]]; then
  # HomeActivity starts the app graph; SystemModule.start then starts CarCoreService (CarCoreService.start).
  mut "am start -a android.intent.action.MAIN -c android.intent.category.HOME"
else
  warn "HOME is '$(current_home || true)', not $OUR_HOME: not bringing it to the front (install.sh sets HOME)"
fi
if [[ $DRY_RUN -eq 1 ]]; then
  info "[dry-run] wait for $OUR_HOME to resume and CarCoreService to run"
else
  resumed=""
  service=0
  for _ in $(seq 1 15); do
    resumed="$(resumed_activity || true)"
    if core_service_running; then service=1; fi
    [[ "$resumed" == "$OUR_HOME" && $service -eq 1 ]] && break
    sleep 1
  done
  if [[ "$resumed" == "$OUR_HOME" ]]; then info "Resumed: $resumed"; else warn "Resumed activity is '${resumed:-none}', expected $OUR_HOME"; fi
  if [[ $service -eq 1 ]]; then info "CarCoreService running"; else warn "CarCoreService not running after 15 s (crash-loop safe mode? deploy/collect.sh, then read the log)"; fi
fi
if [[ $DRY_RUN -eq 1 ]]; then
  info "Done (dry run: nothing changed, no backup made)"
else
  info "Done. Backup: $BACKUP"
  info "Undo: ANDROID_SERIAL=$ANDROID_SERIAL deploy/update.sh --revert $BACKUP"
fi
