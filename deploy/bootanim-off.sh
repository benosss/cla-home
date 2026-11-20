#!/usr/bin/env bash
# PREPARED, NOT RUN. Disables the long boot animation (docs/REQUIREMENTS.md H7 / K3). This is done LAST, on the
# car, together with the owner, after everything else works. Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/bootanim-off.sh [--dry-run] [--yes] [--reboot]
#
# How: AOSP 9's bootanimation checks the system property debug.sf.nobootanimation at start and exits when it is 1.
# The property is set by our own init file, /system/etc/init/clahome-bootanim.rc (`on early-init` / `setprop ...`),
# pushed as a separate file: /system/build.prop, which the whole system boots from, is never edited, so an
# interrupted push can't leave the unit unbootable. The push goes to a temp name, is verified (SHA-1) and then
# moved into place in one rename. The animation files themselves are left in place.
# Backup first: deploy/backups/<time>-bootanim/ gets the current property value and every boot animation/audio file
# found. Undo: deploy/bootanim-restore.sh (deletes the init file).
# Idempotent: running it again changes nothing once the file is in place.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

RC_HOST="$DEPLOY_DIR/clahome-bootanim.rc"
RC_DEVICE="/system/etc/init/clahome-bootanim.rc"
RC_TMP="/system/etc/init/.clahome-bootanim.rc.tmp"
CANDIDATES=(
  /system/media/bootanimation.zip
  /system/media/bootaudio.mp3
  /oem/media/bootanimation.zip
  /product/media/bootanimation.zip
  /vendor/media/bootanimation.zip
)
REBOOT=0
MIN_FREE_KB=1024

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --reboot) REBOOT=1; shift ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

require_serial
[[ -f "$RC_HOST" ]] || die "Missing $RC_HOST"
connect_device
check_device

RC_SHA1="$(host_sha1 "$RC_HOST")"
if [[ "$(device_sha1 "$RC_DEVICE")" == "$RC_SHA1" ]]; then
  info "Boot animation is already disabled by CLA Home ($RC_DEVICE in place). Nothing to do."
  exit 0
fi

echo "This disables the boot animation on $ANDROID_SERIAL from the next boot."
echo "It is meant to be the LAST step, done with the owner."
confirm "Type 'bootanim-off' to continue:" "bootanim-off"

step "Backing up"
BACKUP="$(new_backup_dir bootanim)"
info "Backup folder: $BACKUP"
backup_put "$BACKUP" prop_debug_sf_nobootanimation "$(q getprop debug.sf.nobootanimation)"
backup_file "$BACKUP" "$RC_DEVICE"
for f in "${CANDIDATES[@]}"; do backup_file "$BACKUP" "$f"; done

step "Disabling the boot animation"
remount_system
free_kb="$(q "df -k /system" | awk 'NR==2 {print $4}')"
if [[ $DRY_RUN -eq 0 ]] && ! [[ "$free_kb" =~ ^[0-9]+$ && "$free_kb" -ge $MIN_FREE_KB ]]; then
  die "/system has less than ${MIN_FREE_KB} KB free ('${free_kb:-unknown}'); nothing was changed"
fi
run adb push "$RC_HOST" "$RC_TMP"
if [[ $DRY_RUN -eq 0 && "$(device_sha1 "$RC_TMP")" != "$RC_SHA1" ]]; then
  mut "rm -f $RC_TMP"
  die "The pushed file doesn't match (interrupted push?); nothing was installed"
fi
mut "chown root:root $RC_TMP && chmod 644 $RC_TMP && mv -f $RC_TMP $RC_DEVICE"
mut "restorecon $RC_DEVICE 2>/dev/null || true"
if [[ $DRY_RUN -eq 0 ]]; then
  [[ "$(device_sha1 "$RC_DEVICE")" == "$RC_SHA1" ]] || die "$RC_DEVICE is not in place; undo with deploy/bootanim-restore.sh"
fi

if [[ $REBOOT -eq 1 ]]; then
  run adb reboot
  wait_boot
fi
info "Done. Takes effect at the next boot. Backup: $BACKUP"
info "Undo: ANDROID_SERIAL=$ANDROID_SERIAL deploy/bootanim-restore.sh --backup $BACKUP"
