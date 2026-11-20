#!/usr/bin/env bash
# PREPARED, NOT RUN. Brings the boot animation back after deploy/bootanim-off.sh (docs/REQUIREMENTS.md H7).
# Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/bootanim-restore.sh [--backup deploy/backups/<time>-bootanim]
#                                                                 [--full] [--dry-run] [--yes] [--reboot]
#
# Default: removes only the two lines bootanim-off.sh added to /system/build.prop (marker + property), and puts
# back any boot animation/audio file from the backup that is missing on the unit.
# --full: replaces /system/build.prop with the backed-up copy instead (only if nothing else changed it since:
# the SHA-1 must match what bootanim-off.sh left behind, otherwise it refuses).
# Backs up the current build.prop first to deploy/backups/<time>-bootanim-restore/. Idempotent.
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
SOURCE_BACKUP=""
FULL=0
REBOOT=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --backup) [[ $# -ge 2 ]] || die "--backup needs a folder"; SOURCE_BACKUP="$2"; shift 2 ;;
    --full) FULL=1; shift ;;
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --reboot) REBOOT=1; shift ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

require_serial
[[ -n "$SOURCE_BACKUP" ]] || SOURCE_BACKUP="$(latest_backup bootanim)"
connect_device
check_device

marker_present=0
if q cat "$BUILD_PROP" | grep -qxF "$MARKER"; then marker_present=1; fi
missing=()
for f in "${CANDIDATES[@]}"; do
  name="$(echo "$f" | tr '/' '_')"
  if [[ -n "$SOURCE_BACKUP" && -f "$SOURCE_BACKUP/$name" && "$(q "[ -e '$f' ] && echo yes")" != "yes" ]]; then
    missing+=("$f")
  fi
done
if [[ $marker_present -eq 0 && ${#missing[@]} -eq 0 && $FULL -eq 0 ]]; then
  info "Nothing to restore: the boot animation is not disabled by CLA Home."
  exit 0
fi
confirm "Restore the boot animation on $ANDROID_SERIAL? [y/N]"

step "Backing up the current state"
BACKUP="$(new_backup_dir bootanim-restore)"
info "Backup folder: $BACKUP"
backup_file "$BACKUP" "$BUILD_PROP"

remount_system
if [[ $FULL -eq 1 ]]; then
  [[ -n "$SOURCE_BACKUP" && -s "$SOURCE_BACKUP/_system_build.prop" ]] || die "--full needs a bootanim backup with build.prop"
  # What bootanim-off.sh leaves is the original plus our two lines; refuse if anything else changed since.
  expected="$( (sed '/^debug\.sf\.nobootanimation=/d' "$SOURCE_BACKUP/_system_build.prop"; printf '\n%s\n%s\n' "$MARKER" "$PROP_LINE") | shasum -a 1 | awk '{print $1}')"
  [[ "$(device_sha1 "$BUILD_PROP")" == "$expected" ]] || die "build.prop changed since bootanim-off.sh; use the default (line removal) mode"
  run adb push "$SOURCE_BACKUP/_system_build.prop" "$BUILD_PROP"
  mut "chown root:root $BUILD_PROP && chmod 644 $BUILD_PROP"
elif [[ $marker_present -eq 1 ]]; then
  mut "sed -i '/^# clahome-bootanim-off /d; /^debug\\.sf\\.nobootanimation=1\$/d' $BUILD_PROP"
  original="$(backup_get "$SOURCE_BACKUP" prop_debug_sf_nobootanimation)"
  if [[ "$original" =~ ^[0-9]+$ ]]; then
    # It was set before bootanim-off.sh ran (unusual): put the original value back.
    mut "printf '%s\\n' 'debug.sf.nobootanimation=$original' >> $BUILD_PROP"
  fi
fi
for f in ${missing[@]+"${missing[@]}"}; do
  run adb push "$SOURCE_BACKUP/$(echo "$f" | tr '/' '_')" "$f"
  mut "chown root:root $f && chmod 644 $f"
done

if [[ $DRY_RUN -eq 0 ]] && q cat "$BUILD_PROP" | grep -qxF "$MARKER"; then
  die "The marker is still in build.prop"
fi
if [[ $REBOOT -eq 1 ]]; then
  run adb reboot
  wait_boot
fi
info "Done. The boot animation is back from the next boot. Backup: $BACKUP"
