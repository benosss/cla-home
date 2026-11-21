#!/usr/bin/env bash
# Puts the "Send to CLA" ntfy topic on the head unit (docs/REQUIREMENTS.md C6, docs/SEND-TO-CAR.md section 1).
# HUMAN-SUPERVISED: read it first. deploy/install.sh runs it right after installing the APK; run it alone to
# provision a new or rotated topic without reinstalling. Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/provision-ntfy.sh [options]
#
#   --dry-run      print every device change instead of making it (read-only checks still run)
#   --yes          don't ask for confirmation
#   --no-restart   don't restart CLA Home afterwards (the relay then reads the topic at the next screen on / wake)
#   --remove       delete the topic from the unit instead ("Send to CLA" turns off)
#
# The topic is a secret, kept out of the APK. It comes from ~/.config/cla-home/ntfy_topic and:
#   - is checked on the Mac without being printed: 24-64 characters of A-Z a-z 0-9 _ -, optionally one line ending;
#   - never goes on a command line (argv is visible in `ps` on both ends): it travels as a FILE, either through adb's
#     STDIN (adbd with shell_v2) or with `adb push` of the Mac file (adbd without shell_v2, like the head unit's);
#   - is never echoed, logged or copied into deploy/backups. Nothing is backed up: the Mac file is the source of truth.
#
# What it does (idempotent: an identical, verified topic already on the unit is left alone):
#   1. Checks: ANDROID_SERIAL set, the Mac topic file valid, the rooted Android 9 unit, and CLA Home's
#      device-protected data dir /data/user_de/0/app.clahome (its uid:gid will own the topic). Picks the transport
#      from `adb features`: shell_v2 = stdin; otherwise adb push (without shell_v2, `adb shell` can't end a remote
#      command's stdin, and its exit status is always 0, so that path checks the device's own output instead).
#   2. Puts the topic into /data/user_de/0/app.clahome/files/ (umask 077; a temp file renamed into place, so the app
#      never reads half a file), chowns the dir and the file to the app's uid:gid, sets mode 700 on the dir and 600
#      on the file, and restores the SELinux labels (restorecon -R).
#      - stdin: `cat > files/.ntfy_topic.tmp` reads it from adb's stdin.
#      - push: `adb push <Mac file> /data/local/tmp/clahome-ntfy-<random>`, then ONE device command moves it in
#        (mode 600 first) and removes the pushed temp file on any exit, failure included (trap). Leftovers of an
#        interrupted earlier run (clahome-ntfy-*) are removed first; a failed run removes its own from here too.
#   3. Verifies ON the device, printing only OK or FAIL: owner, modes, and 24-64 characters of [A-Za-z0-9_-]. Then
#      checks the bytes match the Mac file (SHA-1s compared here, never printed).
#   4. Restarts CLA Home (am force-stop, then HOME) so the relay reads the topic at once. Apps > Settings >
#      Send to CLA then shows "Connecting" / "Listening" and the setup QR (docs/SEND-TO-CAR.md section 2).
# Undo: --remove. deploy/rollback.sh also deletes it when it removes the app.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

RESTART=1
REMOVE=0

usage() { sed -n '2,37p' "$0"; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --no-restart) RESTART=0; shift ;;
    --remove) REMOVE=1; shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 2 ;;
  esac
done

# The on-device check. Runs in the unit's sh and prints exactly OK or FAIL (never the topic). @OWNER@ is uid:gid.
# shellcheck disable=SC2016  # expanded on the device, not here
VERIFY_TEMPLATE='f=@FILE@; d=@DIR@; if [ -f "$f" ] && [ "$(stat -c %u:%g:%a "$f")" = "@OWNER@:600" ] && [ "$(stat -c %u:%g:%a "$d")" = "@OWNER@:700" ] && [ "$(wc -c < "$f")" -le 66 ] && [ -z "$(tr -d "A-Za-z0-9_\r\n-" < "$f")" ] && tr -d "\r\n" < "$f" | grep -Eqx "[A-Za-z0-9_-]{24,64}"; then echo OK; else echo FAIL; fi'

# Prints OK or FAIL from the device for owner $1.
verify_on_device() {
  local cmd="$VERIFY_TEMPLATE"
  cmd="${cmd//@FILE@/$NTFY_FILE_DEVICE}"
  cmd="${cmd//@DIR@/$NTFY_DIR_DEVICE}"
  cmd="${cmd//@OWNER@/$1}"
  q "$cmd" || true
}

# Where adb push drops the topic before it is moved in: a random name in /data/local/tmp (not listable by apps).
NTFY_PUSH_PREFIX="/data/local/tmp/clahome-ntfy-"

# 32 random hex characters for the pushed file's name (not a secret, just unguessable and unique per run).
random_suffix() {
  local hex
  hex="$(LC_ALL=C od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
  [[ "$hex" =~ ^[0-9a-f]{32}$ ]] || die "Could not read /dev/urandom for a temp file name"
  printf '%s' "$hex"
}

restart_app() {
  if [[ $RESTART -eq 0 ]]; then
    info "--no-restart: the relay reads the topic at the next app start or screen on / wake"
    return 0
  fi
  mut "am force-stop $OUR_PKG"
  if [[ "$(current_home)" == "$OUR_HOME" ]]; then
    mut "am start -a android.intent.action.MAIN -c android.intent.category.HOME"
  fi
  if [[ $DRY_RUN -eq 0 ]]; then info "CLA Home restarted; it reads the topic as it starts"; fi
}

# ---------------------------------------------------------------------------------------------------------
step "1/4 Checks"
require_serial
if [[ $REMOVE -eq 0 ]]; then
  case "$(ntfy_topic_check "$NTFY_TOPIC_HOST")" in
    ok) info "Topic file OK: $NTFY_TOPIC_HOST (value not shown)" ;;
    missing) die "No topic file at $NTFY_TOPIC_HOST. Create one first (docs/SEND-TO-CAR.md section 1)." ;;
    *) die "$NTFY_TOPIC_HOST must hold 24-64 characters of A-Z a-z 0-9 _ - and at most one line ending (value not shown)." ;;
  esac
fi

step "Connecting to $ANDROID_SERIAL"
connect_device
check_device
# Without shell_v2, `adb shell` can't tell the device command that stdin ended (the write would hang): adb push then.
features="$(adb features 2>/dev/null | tr -d '\r\n' || true)"
if [[ ",$features," == *",shell_v2,"* ]]; then
  TRANSPORT=stdin
else
  TRANSPORT=push
  info "adbd on $ANDROID_SERIAL has no shell_v2: the topic goes over with adb push (a file, never a command line)"
fi

owner="$(q "stat -c %u:%g $NTFY_DATA_DIR_DEVICE" || true)"
app_uid="${owner%%:*}"
if [[ "$owner" =~ ^[0-9]+:[0-9]+$ ]] && ((app_uid >= 10000 && app_uid <= 19999)); then
  info "CLA Home data dir $NTFY_DATA_DIR_DEVICE owned by $owner"
elif [[ $REMOVE -eq 1 && -z "$owner" ]]; then
  info "CLA Home has no data dir on the unit: no topic to remove"
  exit 0
elif [[ $DRY_RUN -eq 1 && -z "$owner" ]]; then
  warn "$NTFY_DATA_DIR_DEVICE doesn't exist yet (CLA Home not installed or not scanned yet); shown as <uid>:<gid>"
  owner="<uid>:<gid>"
elif [[ -z "$owner" ]]; then
  die "$NTFY_DATA_DIR_DEVICE doesn't exist: install CLA Home first (deploy/install.sh), then run this again"
else
  die "$NTFY_DATA_DIR_DEVICE is owned by '$owner', not an app uid (10000-19999); refusing to write the topic"
fi

if [[ $DRY_RUN -eq 1 ]]; then info "DRY RUN: nothing on the device will change"; fi

# ---------------------------------------------------------------------------------------------------------
if [[ $REMOVE -eq 1 ]]; then
  confirm "Delete the Send to CLA topic from $ANDROID_SERIAL? [y/N]"
  step "2/4 Removing the topic"
  mut "rm -f $NTFY_FILE_DEVICE $NTFY_TMP_DEVICE $NTFY_PUSH_PREFIX*"
  step "3/4 Verify"
  if [[ $DRY_RUN -eq 1 ]]; then
    info "[dry-run] check that $NTFY_FILE_DEVICE is gone"
  else
    if [[ "$(q "[ -e $NTFY_FILE_DEVICE ] && echo FAIL || echo OK" || true)" == "OK" ]]; then
      info "On-device check: OK"
    else
      info "On-device check: FAIL"
      die "$NTFY_FILE_DEVICE is still there"
    fi
  fi
  step "4/4 Restart CLA Home"
  restart_app
  info "Done. Send to CLA is off until a topic is provisioned again."
  exit 0
fi

host_hash="$(host_sha1 "$NTFY_TOPIC_HOST")"
if [[ "$(device_sha1 "$NTFY_FILE_DEVICE")" == "$host_hash" && "$(verify_on_device "$owner")" == "OK" ]]; then
  info "The unit already has this topic, with the right owner and modes: nothing to do"
  exit 0
fi
confirm "Write the Send to CLA topic to $ANDROID_SERIAL and restart CLA Home? [y/N]"

# ---------------------------------------------------------------------------------------------------------
if [[ "$TRANSPORT" == stdin ]]; then
  step "2/4 Writing the topic (through stdin, never on a command line)"
  write_cmd="umask 077 && mkdir -p $NTFY_DIR_DEVICE && cat > $NTFY_TMP_DEVICE"
  if [[ $DRY_RUN -eq 1 ]]; then
    printf "    [dry-run] adb shell '%s' < %s\n" "$write_cmd" "$NTFY_TOPIC_HOST"
  elif ! adb shell "$write_cmd" < "$NTFY_TOPIC_HOST" > /dev/null; then
    mut "rm -f $NTFY_TMP_DEVICE" || true
    die "Writing the topic to the unit failed; nothing was put in place"
  fi
  if ! mut "chown $owner $NTFY_DIR_DEVICE $NTFY_TMP_DEVICE && chmod 700 $NTFY_DIR_DEVICE && chmod 600 $NTFY_TMP_DEVICE && mv -f $NTFY_TMP_DEVICE $NTFY_FILE_DEVICE"; then
    mut "rm -f $NTFY_TMP_DEVICE" || true
    die "Setting the owner/mode of the topic failed; the new topic was not put in place"
  fi
  mut "restorecon -R $NTFY_DIR_DEVICE" || warn "restorecon failed on $NTFY_DIR_DEVICE (SELinux is permissive here; the label is checked below)"
else
  step "2/4 Copying the topic (adb push of the file, never on a command line)"
  push_tmp="$NTFY_PUSH_PREFIX$(random_suffix)"
  # One device command, so the trap covers every step: the pushed copy (and the staging file) go on any exit.
  # Without shell_v2 the exit status of `adb shell` is always 0: PLACED / LABELED in the output are the result.
  place_cmd="t=$push_tmp; d=$NTFY_DIR_DEVICE; s=$NTFY_TMP_DEVICE; f=$NTFY_FILE_DEVICE; trap 'rm -f \"\$t\" \"\$s\"' EXIT; umask 077; chmod 600 \"\$t\" && mkdir -p \"\$d\" && mv -f \"\$t\" \"\$s\" && chown $owner \"\$d\" \"\$s\" && chmod 700 \"\$d\" && chmod 600 \"\$s\" && mv -f \"\$s\" \"\$f\" && echo PLACED && restorecon -R \"\$d\" && echo LABELED"
  mut "rm -f $NTFY_PUSH_PREFIX*" || true
  if [[ $DRY_RUN -eq 1 ]]; then
    printf "    [dry-run] adb push %s %s\n" "$NTFY_TOPIC_HOST" "$push_tmp"
    printf "    [dry-run] adb shell '%s'\n" "$place_cmd"
  else
    if ! adb push "$NTFY_TOPIC_HOST" "$push_tmp" > /dev/null 2>&1; then
      adb shell "rm -f $push_tmp" > /dev/null 2>&1 || true
      die "adb push of the topic file failed; nothing was put in place"
    fi
    placed="$(adb shell "$place_cmd" 2>&1 | tr -d '\r' || true)"
    if [[ "$placed" != *PLACED* ]]; then
      # The device-side trap normally removed it already; this covers a dropped connection.
      adb shell "rm -f $push_tmp $NTFY_TMP_DEVICE" > /dev/null 2>&1 || true
      die "Moving the topic into place (owner/mode) failed on the unit; the new topic was not put in place"
    fi
    [[ "$placed" == *LABELED* ]] || warn "restorecon failed on $NTFY_DIR_DEVICE (SELinux is permissive here; the label is checked below)"
  fi
fi

# ---------------------------------------------------------------------------------------------------------
step "3/4 Verify on the unit"
if [[ $DRY_RUN -eq 1 ]]; then
  info "[dry-run] on-device check (owner $owner, modes 700/600, 24-64 chars of [A-Za-z0-9_-]) and SHA-1 against the Mac file"
else
  if [[ "$(verify_on_device "$owner")" == "OK" ]]; then
    info "On-device check: OK"
  else
    info "On-device check: FAIL"
    die "The topic on the unit failed the check (owner, mode or format). Run this again."
  fi
  [[ "$(device_sha1 "$NTFY_FILE_DEVICE")" == "$host_hash" ]] ||
    die "The topic on the unit doesn't match $NTFY_TOPIC_HOST (interrupted write?). Run this again."
  info "Matches the Mac file"
  label="$(q "ls -Zd $NTFY_FILE_DEVICE" || true)"
  [[ "$label" == *app_data_file* ]] || warn "Unexpected SELinux label on $NTFY_FILE_DEVICE (SELinux is permissive here, so the app can still read it)"
fi

# ---------------------------------------------------------------------------------------------------------
step "4/4 Restart CLA Home"
restart_app
info "Done. Apps > Settings > Send to CLA should show Connecting / Listening, and the setup QR (docs/SEND-TO-CAR.md)."
