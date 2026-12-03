#!/usr/bin/env bash
# Puts the stock launcher back as HOME and removes CLA Home from /system (docs/REQUIREMENTS.md H6).
# HUMAN-SUPERVISED. Workflow agents never run this.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/rollback.sh [--backup deploy/backups/<time>-install] [options]
#
#   --backup DIR          the install backup to restore settings from (default: the newest *-install backup)
#   --dry-run             print every device change instead of making it
#   --yes                 don't ask for confirmation
#   --no-reboot           skip the final reboot (the package manager forgets CLA Home only after one)
#
# What it does (idempotent):
#   1. Backs up what it is about to change to deploy/backups/<time>-rollback/ (current HOME, settings, our files).
#   2. Restores the stock HOME (com.touchus.benchilauncher/.Launcher, or the HOME recorded in the backup).
#   3. Resets CLA Home's AOT compile (cmd package compile --reset app.clahome) and removes a /data update made by
#      deploy/update.sh (pm uninstall app.clahome on an updated system app removes only the update; without this,
#      Android 9 would keep the update as a plain app once the /system copy is gone). Then removes our files:
#      /system/priv-app/ClaHome, the privapp whitelist, the optional multi-display XML, and the
#      Send-to-CLA topic (/data/user_de/0/app.clahome/files/ntfy_topic, deleted explicitly and never backed up).
#      (The package manager wipes /data/data/app.clahome and /data/user_de/0/app.clahome itself when it no longer
#      finds the APK at boot; the explicit delete also covers --no-reboot.)
#   4. Restores the settings: screen_off_timeout=60000 and stay_on_while_plugged_in=0 (the stock values),
#      enable_freeform_support as before the install, our notification-listener grant removed, and ZLink's (CarPlay)
#      hidden state as the install backup recorded it (zlink_hidden; left as it is when the backup has no value).
#   5. Reboots and checks the stock launcher is HOME again.
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

INSTALL_BACKUP=""
REBOOT=1

usage() { sed -n '2,25p' "$0"; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --backup) [[ $# -ge 2 ]] || die "--backup needs a folder"; INSTALL_BACKUP="$2"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    --no-reboot) REBOOT=0; shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 2 ;;
  esac
done

# ZLink's (CarPlay) `pm hide` state for user 0: true, false, or empty when unknown.
zlink_hidden_state() { q dumpsys package "$ZLINK_PKG" | grep -m1 -o 'hidden=[a-z]*' | cut -d= -f2 || true; }

require_serial
[[ -n "$INSTALL_BACKUP" ]] || INSTALL_BACKUP="$(latest_backup install)"
if [[ -n "$INSTALL_BACKUP" ]]; then
  [[ -f "$INSTALL_BACKUP/state.env" ]] || die "Not an install backup: $INSTALL_BACKUP"
  echo "Using install backup: $INSTALL_BACKUP"
else
  warn "No install backup found; restoring the stock defaults only"
fi

step "Connecting to $ANDROID_SERIAL"
connect_device
check_device
if [[ $DRY_RUN -eq 1 ]]; then info "DRY RUN: nothing on the device will change"; fi
confirm "Remove CLA Home from $ANDROID_SERIAL and restore the stock launcher? [y/N]"

# ---------------------------------------------------------------------------------------------------------
step "1/5 Backing up the current state"
BACKUP="$(new_backup_dir rollback)"
info "Backup folder: $BACKUP"
backup_put "$BACKUP" home "$(current_home)"
backup_put "$BACKUP" freeform "$(q settings get global enable_freeform_support)"
backup_put "$BACKUP" screen_off_timeout "$(q settings get system screen_off_timeout)"
backup_put "$BACKUP" stay_on_while_plugged_in "$(q settings get global stay_on_while_plugged_in)"
backup_put "$BACKUP" notification_listeners "$(q settings get secure enabled_notification_listeners)"
backup_put "$BACKUP" zlink_hidden "$(zlink_hidden_state)"
backup_file "$BACKUP" "$PRIVAPP_APK"
backup_file "$BACKUP" "$PRIVAPP_XML_DEVICE"
backup_file "$BACKUP" "$MULTIDISPLAY_XML_DEVICE"

# ---------------------------------------------------------------------------------------------------------
step "2/5 Stock launcher back as HOME"
home="$STOCK_HOME"
recorded="$(backup_get "${INSTALL_BACKUP:-/nonexistent}" home)"
if [[ "$recorded" == "$STOCK_PKG/"* ]]; then home="$recorded"; fi
if [[ "$(current_home)" == "$home" ]]; then
  info "$home is already HOME"
else
  mut "cmd package set-home-activity $home"
fi

# ---------------------------------------------------------------------------------------------------------
step "3/5 Removing CLA Home files"
mut "cmd notification disallow_listener $LISTENER 2>/dev/null || true"
mut "am force-stop $OUR_PKG"
installed_state="$(pkg_state "$(our_package_dump || true)")"
if [[ "$installed_state" != "none" ]]; then
  # Undo of the AOT compile done by install.sh / update.sh.
  mut "cmd package compile --reset $OUR_PKG" || warn "cmd package compile --reset failed (harmless: the package goes at the reboot)"
fi
if [[ "$installed_state" == "system+update" || "$installed_state" == "data" ]]; then
  # The update from deploy/update.sh lives in /data/app. For an updated system app this removes only the update.
  mut "pm uninstall $OUR_PKG" || warn "Could not remove the /data update of $OUR_PKG; after the reboot run: adb shell pm uninstall $OUR_PKG"
fi
# The secret Send-to-CLA topic goes now, whatever happens to the rest of the app data (never backed up).
mut "rm -f $NTFY_FILE_DEVICE $NTFY_TMP_DEVICE"
if [[ "$(q "[ -e '$PRIVAPP_DIR' ] || [ -e '$PRIVAPP_XML_DEVICE' ] || [ -e '$MULTIDISPLAY_XML_DEVICE' ] && echo yes")" == "yes" ]]; then
  remount_system
  mut "rm -rf $PRIVAPP_DIR"
  mut "rm -f $PRIVAPP_XML_DEVICE $MULTIDISPLAY_XML_DEVICE"
else
  info "No CLA Home files on /system"
fi

# ---------------------------------------------------------------------------------------------------------
step "4/5 Restoring settings"
mut "settings put system screen_off_timeout 60000"
mut "settings put global stay_on_while_plugged_in 0"
freeform="$(backup_get "${INSTALL_BACKUP:-/nonexistent}" freeform)"
if [[ -z "$freeform" || "$freeform" == "null" ]]; then
  mut "settings delete global enable_freeform_support"
elif [[ "$freeform" =~ ^[01]$ ]]; then
  mut "settings put global enable_freeform_support $freeform"
fi
# ZLink (CarPlay): back to the hidden state the install backup recorded. CLA Home hides and unhides it at runtime, so
# whatever it is now says nothing about the stock state.
zlink_recorded="$(backup_get "${INSTALL_BACKUP:-/nonexistent}" zlink_hidden)"
if ! q pm list packages -u | grep -qx "package:$ZLINK_PKG"; then
  info "$ZLINK_PKG is not installed; nothing to restore"
elif [[ "$zlink_recorded" == "true" ]]; then
  mut "pm hide $ZLINK_PKG"
elif [[ "$zlink_recorded" == "false" ]]; then
  mut "pm unhide $ZLINK_PKG"
else
  warn "The install backup has no ZLink state; ZLink (CarPlay) left as it is ($(zlink_hidden_state | sed 's/^$/unknown/'))"
fi

# ---------------------------------------------------------------------------------------------------------
step "5/5 Reboot and verify"
if [[ $REBOOT -eq 1 ]]; then
  run adb reboot
  wait_boot
  if [[ $DRY_RUN -eq 0 ]]; then
    [[ "$(current_home)" == "$home" ]] || warn "HOME is '$(current_home)', expected $home"
    if q pm path "$OUR_PKG" | grep -q '^package:'; then warn "$OUR_PKG is still installed"; fi
    if [[ "$(q "[ -e $NTFY_FILE_DEVICE ] && echo yes" || true)" == "yes" ]]; then
      warn "The Send to CLA topic is still on the unit: delete $NTFY_FILE_DEVICE"
    fi
  fi
else
  info "--no-reboot: reboot the unit to finish (the package manager drops CLA Home at the next boot)"
fi
info "Done. Backup of the pre-rollback state: $BACKUP"
