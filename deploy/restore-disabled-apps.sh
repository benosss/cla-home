#!/usr/bin/env bash
# Re-enables every app disabled during the 2026-11-20 clean-up (deploy/disabled-apps.txt). Human-supervised.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/restore-disabled-apps.sh [--dry-run] [--yes]
#
# Idempotent (pm enable on an enabled package is a no-op). Records the disabled list before it starts in
# deploy/backups/<time>-restore-apps/.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    -h|--help) sed -n '2,7p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

require_serial
connect_device
check_device
confirm "Re-enable the apps listed in deploy/disabled-apps.txt on $ANDROID_SERIAL? [y/N]"

BACKUP="$(new_backup_dir restore-apps)"
if [[ $DRY_RUN -eq 0 ]]; then q pm list packages -d > "$BACKUP/disabled-packages.txt"; fi
while IFS= read -r pkg || [[ -n "$pkg" ]]; do
  [[ "$pkg" =~ ^[A-Za-z0-9_.]+$ ]] || continue
  mut "pm enable $pkg"
done < "$DEPLOY_DIR/disabled-apps.txt"
info "Done. Previous disabled list: $BACKUP/disabled-packages.txt"
