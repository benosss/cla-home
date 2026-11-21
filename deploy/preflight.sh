#!/usr/bin/env bash
# READ-ONLY readiness check before every car session (docs/CAR-TEST.md "Before you go"). It never changes the unit:
# only adb connect/get-state/features and read-only shell queries (getprop, pm path/list, dumpsys, df, cat, id, wm
# size). DeployScriptsTest proves it issues no mutating command.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/preflight.sh [--apk PATH] [--dry-run]
#
#   --apk PATH   the build you are about to deploy (default app/build/outputs/apk/release/ClaHome-release.apk)
#   --dry-run    accepted for symmetry with the other scripts; preflight is read-only either way
#
# One line per check: OK, WARN (works, but read the note) or FAIL (fix it before the session). Exit 0 only if no
# check FAILed ("READY"); 1 otherwise ("NOT READY").
#   Mac:    adb on PATH; ANDROID_SERIAL set; the release APK exists, is platform-signed, its versionCode (and whether it
#           is newer than the installed one); the secret files exist (printed as True/False only, never read out,
#           except the ntfy topic's format check, which prints ok/missing/invalid); the newest backup folder.
#   Unit:   answers; Android 9 (SDK 28); looks like this unit (MT6771, 1920x720, test-keys, same fingerprint as the
#           last install backup); adbd is root; shell_v2 (info only: provision-ntfy.sh falls back to adb push); the stock launcher is present, enabled
#           and its MainService runs; the current HOME; CLA Home's install state (none / system / system + data
#           update) with versionCodes; free space on /system and /data.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

APK="$REPO_DIR/app/build/outputs/apk/release/ClaHome-release.apk"

usage() { sed -n '2,20p' "$0"; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --apk) [[ $# -ge 2 ]] || die "--apk needs a path"; APK="$2"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 2 ;;
  esac
done

FAILS=0
WARNS=0
ok() { printf 'OK    %-22s %s\n' "$1" "$2"; }
wa() { printf 'WARN  %-22s %s\n' "$1" "$2"; WARNS=$((WARNS + 1)); }
fa() { printf 'FAIL  %-22s %s\n' "$1" "$2"; FAILS=$((FAILS + 1)); }
# Read-only query that never ends the script (a failing query is just an empty answer here).
qq() { q "$@" || true; }
# True/False for a path, never its content.
present() { if [[ -e "$1" ]]; then echo True; else echo False; fi; }

echo "CLA Home preflight (read-only) $(date '+%Y-%m-%d %H:%M:%S')"
if [[ $DRY_RUN -eq 1 ]]; then echo "(--dry-run: preflight never changes anything anyway)"; fi

# ---------------------------------------------------------------------------------------------------------
# Mac side
if command -v adb >/dev/null 2>&1; then ok "adb" "$(command -v adb)"; else fa "adb" "not on PATH (install platform-tools)"; fi

APK_VC=""
if [[ -f "$APK" ]]; then
  ok "release APK" "$APK ($(wc -c < "$APK" | tr -d ' ') bytes)"
  if [[ -x "$(build_tools)/apksigner" ]]; then
    signers="$(apk_signers "$APK" || true)"
    if [[ "$signers" == "$EXPECTED_SHA1" ]]; then ok "APK signer" "$signers (platform key)"; else fa "APK signer" "${signers:-none}, expected $EXPECTED_SHA1"; fi
  else
    fa "APK signer" "apksigner not found in $(build_tools)"
  fi
  if [[ -x "$(build_tools)/aapt2" ]]; then
    APK_VC="$(apk_badging "$APK" versionCode)"
    apk_name="$(apk_badging "$APK" name)"
    if [[ "$apk_name" != "$OUR_PKG" ]]; then fa "APK package" "'$apk_name', expected $OUR_PKG"; fi
    if [[ "$APK_VC" =~ ^[0-9]+$ ]]; then
      ok "APK version" "$(apk_badging "$APK" versionName) ($APK_VC)"
      ((APK_VC > 1000)) || wa "APK version" "versionCode $APK_VC: built without git? update.sh/install.sh compare versionCodes"
    else
      fa "APK version" "could not read the versionCode (aapt2 dump badging)"
    fi
  else
    fa "APK version" "aapt2 not found in $(build_tools)"
  fi
else
  fa "release APK" "missing: $APK (build: scripts/gradle-locked.sh assembleRelease --console=plain)"
fi

cfg="$HOME/.config/cla-home"
ntfy="$(ntfy_topic_check "$NTFY_TOPIC_HOST")"
case "$ntfy" in
  ok) ok "secret: ntfy_topic" "True (format ok, value not shown)" ;;
  missing) wa "secret: ntfy_topic" "False (Send to CLA stays off; docs/SEND-TO-CAR.md section 1)" ;;
  *) fa "secret: ntfy_topic" "True but invalid (install.sh would stop; value not shown)" ;;
esac
if [[ "$(present "$cfg/spotify_client_id")" == True ]]; then ok "secret: spotify id" "True"; else wa "secret: spotify id" "False (the build has no Spotify sign-in)"; fi
if [[ "$(present "$cfg/keys/platform.pk8")" == True && "$(present "$cfg/keys/platform.x509.pem")" == True ]]; then
  ok "secret: platform key" "True"
else
  wa "secret: platform key" "False (new release builds can't be signed)"
fi
newest="$(find "$DEPLOY_DIR/backups" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort | tail -n 1 || true)"
ok "newest backup" "${newest:-none yet}"
last_install="$(latest_backup install)"

# ---------------------------------------------------------------------------------------------------------
# Unit side
if [[ -z "${ANDROID_SERIAL:-}" ]]; then
  fa "ANDROID_SERIAL" "not set (e.g. export ANDROID_SERIAL=192.168.100.15:5678)"
elif ! command -v adb >/dev/null 2>&1; then
  fa "device" "no adb"
else
  export ANDROID_SERIAL
  ok "ANDROID_SERIAL" "$ANDROID_SERIAL"
  if [[ "$ANDROID_SERIAL" == *:* ]]; then adb connect "$ANDROID_SERIAL" >/dev/null 2>&1 || true; fi
  if [[ "$(adb get-state 2>/dev/null || true)" != "device" ]]; then
    fa "device" "$ANDROID_SERIAL does not answer (same Wi-Fi? ignition on? network adb on?)"
  else
    ok "device" "answers"
    sdk="$(qq getprop ro.build.version.sdk)"
    if [[ "$sdk" == "28" ]]; then ok "Android" "SDK 28 (Android 9)"; else fa "Android" "SDK '$sdk', expected 28: wrong device?"; fi

    platform="$(qq getprop ro.board.platform)"
    fingerprint="$(qq getprop ro.build.fingerprint)"
    size="$(qq wm size | sed -n 's/^Physical size: //p' | head -n 1)"
    identity="platform=${platform:-?} screen=${size:-?}"
    if [[ "$platform" == *mt6771* && "$size" == "1920x720" ]]; then ok "unit" "$identity"; else wa "unit" "$identity (expected mt6771 and 1920x720): is this the CLA unit?"; fi
    if [[ "$fingerprint" == *test-keys* ]]; then ok "fingerprint" "$fingerprint"; else wa "fingerprint" "$fingerprint (expected AOSP test-keys: the platform-signed APK needs them)"; fi
    if [[ -n "$last_install" ]]; then
      recorded="$(backup_get "$last_install" fingerprint)"
      if [[ -n "$recorded" && "$recorded" != "$fingerprint" ]]; then
        wa "same unit/firmware" "fingerprint differs from $(basename "$last_install") ($recorded): firmware update or another unit"
      fi
    fi

    uid="$(qq id -u)"
    if [[ "$uid" == "0" ]]; then ok "adbd root" "yes"; else fa "adbd root" "id -u = '$uid' (the deploy scripts need root adbd)"; fi
    features="$(adb features 2>/dev/null | tr -d '\r\n' || true)"
    if [[ ",$features," == *",shell_v2,"* ]]; then ok "adb shell_v2" "yes"; else ok "adb shell_v2" "no (provision-ntfy.sh uses adb push instead)"; fi

    if q pm path "$STOCK_PKG" | grep -q '^package:'; then
      if q pm list packages -d | grep -qx "package:$STOCK_PKG"; then
        fa "stock launcher" "$STOCK_PKG is DISABLED (CLA Home needs its MainService; pm enable it)"
      else
        ok "stock launcher" "present and enabled"
      fi
    else
      fa "stock launcher" "$STOCK_PKG not found: wrong device?"
    fi
    if q dumpsys activity services "$STOCK_PKG" | grep -q "$STOCK_PKG/.MainService"; then
      ok "stock MainService" "running"
    else
      wa "stock MainService" "not running (no CAN/BT/radio until the stock Launcher starts it; CLA Home's watchdog does)"
    fi
    home="$(current_home || true)"
    ok "HOME" "${home:-?}"

    dump="$(our_package_dump || true)"
    state="$(pkg_state "$dump")"
    active_vc="$(pkg_field "$(pkg_block "$dump" "Packages:")" versionCode)"
    system_vc="$(pkg_field "$(pkg_block "$dump" "Hidden system packages:")" versionCode)"
    case "$state" in
      none) ok "CLA Home" "not installed (session 1: install.sh)" ;;
      system) ok "CLA Home" "system ($active_vc)" ;;
      system+update) ok "CLA Home" "system ($system_vc) + data update ($active_vc)" ;;
      *) wa "CLA Home" "installed as a plain /data app ($active_vc), not a system app: run rollback.sh, then install.sh" ;;
    esac
    if [[ "$APK_VC" =~ ^[0-9]+$ && "$active_vc" =~ ^[0-9]+$ ]]; then
      if ((APK_VC > active_vc)); then
        ok "APK vs installed" "$APK_VC is newer than $active_vc"
      elif ((APK_VC == active_vc)); then
        wa "APK vs installed" "$APK_VC is already installed (nothing new to deploy)"
      else
        wa "APK vs installed" "$APK_VC is OLDER than the installed $active_vc (update.sh would downgrade)"
      fi
      if [[ "$state" == "system+update" ]] && ((active_vc >= APK_VC)); then
        wa "install.sh" "would stop: the /data update ($active_vc) >= this APK; use update.sh (or update.sh --revert)"
      fi
    fi
    if [[ "$state" != "none" && "$state" != "data" ]]; then
      if [[ "$(qq "[ -d $PRIVAPP_DIR ] && echo yes")" == "yes" ]]; then ok "priv-app dir" "$PRIVAPP_DIR"; else wa "priv-app dir" "$PRIVAPP_DIR missing"; fi
    fi
    info_line="$(qq getprop ro.debuggable)"
    ok "ro.debuggable" "${info_line:-?} (1 allows update.sh --revert to downgrade)"

    df_out="$(qq df -k /system /data)"
    sys_free="$(awk '$NF == "/system" || $NF == "/" { print $(NF-2); exit }' <<<"$df_out")"
    data_free="$(awk '$NF == "/data" { print $(NF-2); exit }' <<<"$df_out")"
    apk_kb=4096
    if [[ -f "$APK" ]]; then apk_kb=$(( ($(wc -c < "$APK") + 1023) / 1024 )); fi
    if [[ "$sys_free" =~ ^[0-9]+$ ]]; then
      if [[ "$state" == "none" ]] && ((sys_free < apk_kb + 1024)); then
        fa "/system free" "${sys_free} KB (the APK needs ${apk_kb} KB + 1 MB)"
      else
        ok "/system free" "${sys_free} KB"
      fi
    else
      wa "/system free" "unknown (df)"
    fi
    if [[ "$data_free" =~ ^[0-9]+$ ]]; then
      if ((data_free < 204800)); then wa "/data free" "${data_free} KB (< 200 MB)"; else ok "/data free" "${data_free} KB"; fi
    else
      wa "/data free" "unknown (df)"
    fi
  fi
fi

echo
if ((FAILS == 0)); then
  echo "READY ($WARNS warning(s))"
  exit 0
fi
echo "NOT READY: $FAILS check(s) failed, $WARNS warning(s)"
exit 1
