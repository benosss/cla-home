#!/usr/bin/env bash
# PREPARED, NOT RUN. Brings the boot animation back after deploy/bootanim-off.sh (docs/REQUIREMENTS.md H7).
# Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/bootanim-restore.sh [--backup deploy/backups/<time>-bootanim]
#                                                                 [--dry-run] [--yes] [--reboot]
#
# Deletes /system/etc/init/clahome-bootanim.rc (the only thing bootanim-off.sh installs) and puts back any boot
# animation/audio file from the backup that is missing on the unit. /system/build.prop is never touched; an older
# build.prop line from a pre-release version of bootanim-off.sh (marker "# clahome-bootanim-off") is removed if found.
# Backs up the current init file first to deploy/backups/<time>-bootanim-restore/. Idempotent.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

RC_DEVICE="/system/etc/init/clahome-bootanim.rc"
LEGACY_MARKER="# clahome-bootanim-off (deploy/bootanim-off.sh; undo with deploy/bootanim-restore.sh)"
BUILD_PROP="/system/build.prop"
CANDIDATES=(
  /system/media/bootanimation.zip
  /system/media/bootaudio.mp3
  /oem/media/bootanimation.zip
  /product/media/bootanimation.zip
  /vendor/media/bootanimation.zip
)
SOURCE_BACKUP=""
REBOOT=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --backup) [[ $# -ge 2 ]] || die "--backup needs a folder"; SOURCE_BACKUP="$2"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --reboot) REBOOT=1; shift ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

require_serial
[[ -n "$SOURCE_BACKUP" ]] || SOURCE_BACKUP="$(latest_backup bootanim)"
connect_device
check_device

rc_present=0
if [[ "$(q "[ -e '$RC_DEVICE' ] && echo yes")" == "yes" ]]; then rc_present=1; fi
legacy_present=0
if q cat "$BUILD_PROP" | grep -qxF "$LEGACY_MARKER"; then legacy_present=1; fi
missing=()
for f in "${CANDIDATES[@]}"; do
  name="$(echo "$f" | tr '/' '_')"
  if [[ -n "$SOURCE_BACKUP" && -f "$SOURCE_BACKUP/$name" && "$(q "[ -e '$f' ] && echo yes")" != "yes" ]]; then
    missing+=("$f")
  fi
done
if [[ $rc_present -eq 0 && $legacy_present -eq 0 && ${#missing[@]} -eq 0 ]]; then
  info "Nothing to restore: the boot animation is not disabled by CLA Home."
  exit 0
fi
confirm "Restore the boot animation on $ANDROID_SERIAL? [y/N]"

step "Backing up the current state"
BACKUP="$(new_backup_dir bootanim-restore)"
info "Backup folder: $BACKUP"
backup_file "$BACKUP" "$RC_DEVICE"

remount_system
if [[ $rc_present -eq 1 ]]; then
  mut "rm -f $RC_DEVICE"
fi
if [[ $legacy_present -eq 1 ]]; then
  backup_file "$BACKUP" "$BUILD_PROP"
  mut "sed -i '/^# clahome-bootanim-off /d; /^debug\\.sf\\.nobootanimation=1\$/d' $BUILD_PROP"
fi
for f in ${missing[@]+"${missing[@]}"}; do
  run adb push "$SOURCE_BACKUP/$(echo "$f" | tr '/' '_')" "$f"
  mut "chown root:root $f && chmod 644 $f"
done

if [[ $DRY_RUN -eq 0 && "$(q "[ -e '$RC_DEVICE' ] && echo yes")" == "yes" ]]; then
  die "$RC_DEVICE is still there"
fi
if [[ $REBOOT -eq 1 ]]; then
  run adb reboot
  wait_boot
fi
info "Done. The boot animation is back from the next boot. Backup: $BACKUP"
