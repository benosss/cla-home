#!/usr/bin/env bash
# PREPARED, NOT RUN. Disables the long boot animation (docs/REQUIREMENTS.md H7 / K3). This is done LAST, on the
# car, together with the owner, after everything else works. Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/bootanim-off.sh [--dry-run] [--yes] [--reboot]
#
# How: AOSP 9's bootanimation checks the system property debug.sf.nobootanimation at start and exits when it
# is 1. The property is set persistently by appending it to /system/build.prop (with a marker comment), so it
# applies from the next boot. The animation files themselves are left in place.
# Backup first: deploy/backups/<time>-bootanim/ gets /system/build.prop and every boot animation/audio file
# found, plus the current property values. Undo: deploy/bootanim-restore.sh.
# Idempotent: running it again changes nothing once the marker is present.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

MARKER="# clahome-bootanim-off (deploy/bootanim-off.sh; undo with deploy/bootanim-restore.sh)"
PROP_LINE="debug.sf.nobootanimation=1"
BUILD_PROP="/system/build.prop"
CANDIDATES=(
  /system/media/bootanimation.zip
  /system/media/bootaudio.mp3
  /oem/media/bootanimation.zip
  /product/media/bootanimation.zip
  /vendor/media/bootanimation.zip
)
REBOOT=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --reboot) REBOOT=1; shift ;;
    -h|--help) sed -n '2,13p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

require_serial
connect_device
check_device

if q cat "$BUILD_PROP" | grep -qxF "$MARKER"; then
  info "Boot animation is already disabled by CLA Home (marker present). Nothing to do."
  exit 0
fi

echo "This disables the boot animation on $ANDROID_SERIAL from the next boot."
echo "It is meant to be the LAST step, done with the owner."
confirm "Type 'bootanim-off' to continue:" "bootanim-off"

step "Backing up"
BACKUP="$(new_backup_dir bootanim)"
info "Backup folder: $BACKUP"
backup_put "$BACKUP" prop_debug_sf_nobootanimation "$(q getprop debug.sf.nobootanimation)"
backup_put "$BACKUP" build_prop_sha1 "$(device_sha1 "$BUILD_PROP")"
backup_file "$BACKUP" "$BUILD_PROP"
for f in "${CANDIDATES[@]}"; do backup_file "$BACKUP" "$f"; done
if [[ $DRY_RUN -eq 0 && ! -s "$BACKUP/_system_build.prop" ]]; then
  die "Could not back up $BUILD_PROP; nothing was changed"
fi

step "Disabling the boot animation"
remount_system
# Drop any earlier value of the property, then append ours with the marker (toybox sed and sh on the unit).
mut "sed -i '/^debug\\.sf\\.nobootanimation=/d' $BUILD_PROP && printf '\\n%s\\n%s\\n' '$MARKER' '$PROP_LINE' >> $BUILD_PROP"
mut "chmod 644 $BUILD_PROP"
if [[ $DRY_RUN -eq 0 ]]; then
  q cat "$BUILD_PROP" | grep -qxF "$PROP_LINE" || die "build.prop was not updated; restore with deploy/bootanim-restore.sh --backup $BACKUP"
fi

if [[ $REBOOT -eq 1 ]]; then
  run adb reboot
  wait_boot
fi
info "Done. Takes effect at the next boot. Backup: $BACKUP"
info "Undo: ANDROID_SERIAL=$ANDROID_SERIAL deploy/bootanim-restore.sh --backup $BACKUP"
