#!/usr/bin/env bash
# READ-ONLY evidence capture after a car test (docs/CAR-TEST.md "After each session"). It never changes the unit
# (DeployScriptsTest proves it issues no mutating command); the one exception is the explicit --reset-gfx, which only
# resets CLA Home's frame statistics. Captures stay on this Mac (deploy/captures/ is git-ignored): never commit or
# share them.
#
#   ANDROID_SERIAL=192.168.100.15:5678 deploy/collect.sh [options]
#
#   --minutes N    log window: the last N minutes (default 30)
#   --label TEXT   appended to the folder name, e.g. session1-parked (letters, digits, - and _ only)
#   --framestats   add per-frame timings to gfxinfo (dumpsys gfxinfo app.clahome framestats)
#   --reset-gfx    after capturing, reset CLA Home's frame stats, so the NEXT capture covers only what happens in
#                  between (per-moment jank: collect.sh --reset-gfx; do the moment; collect.sh)
#   --screenshot   also capture the screen. Asks first: the screen may show caller names and numbers, or the
#                  Send-to-CLA setup QR (a secret). Refused unless the service dump says the setup code is hidden.
#   --out DIR      write here instead of deploy/captures/<time>[-label]/
#   --dry-run      run the read-only queries and write the capture, but only print --reset-gfx and skip the screenshot
#   --yes          don't ask (the screenshot question)
#
# Writes into the capture folder:
#   README.txt     what this is; logcat may include phonebook lines from the stock BT module
#   summary.txt    versions, uptime, crash count, janky frames and the 90th percentile, the CAN frame rate, relay state
#   dump.txt       the CLA Home service dump (no PII, no secrets: system/diag/DiagnosticsDump.kt)
#   logcat.txt     the last N minutes: CLA Home's own lines (its uid), driverlog_canbox, listenlogread, AndroidRuntime
#                  and FATAL lines, ActivityManager lines about app.clahome or com.waze (logcat -v time -v uid)
#   gfxinfo.txt, meminfo.txt, top.txt, activities.txt (intent data redacted), windows.txt,
#   package.txt (version, flags, granted lines), listener.txt, props.txt (ro.build.*), screen.png (--screenshot)
#   checks.txt     targeted DEVICE-VERIFY probes (docs/CAR-TEST.md): multi-display/freeform features, Waze resizeability,
#                  who sent the MCU broadcasts (callerUid), power/screen state, the boot-animation property, the window
#                  stack (floating ball, stock call dialog, our overlay window), STREAM_MUSIC levels, our processes and
#                  their logcat children
set -euo pipefail
# shellcheck source=deploy/common.sh
source "$(cd "$(dirname "$0")" && pwd)/common.sh"

MINUTES=30
LABEL=""
FRAMESTATS=0
RESET_GFX=0
SCREENSHOT=0
OUT=""
SERVICE="$OUR_PKG/.system.CarCoreService"

usage() { sed -n '2,31p' "$0"; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --minutes) [[ $# -ge 2 && "$2" =~ ^[0-9]+$ && "$2" -ge 1 && "$2" -le 1440 ]] || die "--minutes needs 1-1440"; MINUTES="$2"; shift 2 ;;
    --label) [[ $# -ge 2 && "$2" =~ ^[A-Za-z0-9_-]{1,40}$ ]] || die "--label: 1-40 letters, digits, - or _"; LABEL="$2"; shift 2 ;;
    --framestats) FRAMESTATS=1; shift ;;
    --reset-gfx) RESET_GFX=1; shift ;;
    --screenshot) SCREENSHOT=1; shift ;;
    --out) [[ $# -ge 2 ]] || die "--out needs a folder"; OUT="$2"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    --yes) ASSUME_YES=1; shift ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 2 ;;
  esac
done

require_serial
connect_device
[[ "$(q getprop ro.build.version.sdk)" == "28" ]] || die "Expected the Android 9 head unit (SDK 28) on $ANDROID_SERIAL"

stamp="$(date +%Y%m%d-%H%M%S)"
[[ -n "$OUT" ]] || OUT="$DEPLOY_DIR/captures/$stamp${LABEL:+-$LABEL}"
mkdir -p "$OUT"
chmod 700 "$OUT" 2>/dev/null || true
step "Capturing to $OUT"
if [[ $DRY_RUN -eq 1 ]]; then info "DRY RUN: nothing on the device will change (the capture is still written)"; fi

cat > "$OUT/README.txt" <<EOF
CLA Home car-test capture, $(date '+%Y-%m-%d %H:%M:%S %Z'), unit $ANDROID_SERIAL${LABEL:+, label $LABEL}.
LOCAL ONLY. Never commit, upload or share this folder (deploy/captures/ is git-ignored).
logcat.txt may include phonebook lines (names, numbers) from the stock BT module, and Waze/ActivityManager lines.
dump.txt is CLA Home's own diagnostics dump: states and rates only, no PII, no secrets.
activities.txt has intent data (dat=...) redacted. screen.png exists only if --screenshot was used and confirmed.
Read summary.txt first. Made by deploy/collect.sh (read-only).
EOF

# ---------------------------------------------------------------------------------------------------------
step "Service dump"
q dumpsys activity service "$SERVICE" > "$OUT/dump.txt" || true
if ! grep -q '^CLA Home diagnostics' "$OUT/dump.txt"; then
  warn "No CLA Home dump: CarCoreService isn't running (not installed, crash-loop safe mode, or starting)"
fi
dump_value() { sed -n "s/^$1: //p" "$OUT/dump.txt" | head -n 1; }

step "logcat (last $MINUTES min)"
now_epoch="$(q date +%s || true)"
since=""
if [[ "$now_epoch" =~ ^[0-9]+$ ]]; then
  since="$(q date -d "@$((now_epoch - MINUTES * 60))" +"'%m-%d %H:%M:%S.000'" || true)"
fi
our_uid="$(q dumpsys package "$OUR_PKG" | sed -n 's/^ *userId=\([0-9]*\).*/\1/p' | head -n 1 || true)"
if [[ "$since" =~ ^[0-9]{2}-[0-9]{2}\ [0-9:.]+$ ]]; then
  raw="$(q logcat -d -b main,system,crash -v time -v uid -T "'$since'" || true)"
else
  warn "Could not read the unit's clock; capturing the whole log buffer instead of $MINUTES min"
  raw="$(q logcat -d -b main,system,crash -v time -v uid || true)"
fi
filter='/(driverlog_canbox|listenlogread|AndroidRuntime)\(|FATAL|/ActivityManager\(.*(app\.clahome|com\.waze)'
if [[ "$our_uid" =~ ^[0-9]+$ ]]; then filter="$filter|\\( *$our_uid:"; fi
grep -E "$filter" <<<"$raw" > "$OUT/logcat.txt" || true
info "$(wc -l < "$OUT/logcat.txt" | tr -d ' ') lines kept of $(wc -l <<<"$raw" | tr -d ' ')"

step "Frames, memory, CPU"
if [[ $FRAMESTATS -eq 1 ]]; then
  q dumpsys gfxinfo "$OUR_PKG" framestats > "$OUT/gfxinfo.txt" || true
else
  q dumpsys gfxinfo "$OUR_PKG" > "$OUT/gfxinfo.txt" || true
fi
q dumpsys meminfo "$OUR_PKG" > "$OUT/meminfo.txt" || true
q top -b -n 1 -m 15 > "$OUT/top.txt" || true

step "Activities, windows, package, listener, props"
# Intent data can carry a destination (waze://?ll=...): redacted.
q dumpsys activity activities | sed -E 's/dat=[^ }]*/dat=<redacted>/g' > "$OUT/activities.txt" || true
q dumpsys window displays > "$OUT/windows.txt" || true
q dumpsys package "$OUR_PKG" |
  grep -E '^(Packages|Hidden system packages):|Package \[|codePath=|versionCode=|versionName=|pkgFlags=|privateFlags=|timeStamp=|lastUpdateTime=|granted=' \
    > "$OUT/package.txt" || true
{
  if q settings get secure enabled_notification_listeners | grep -q "$LISTENER"; then
    echo "enabled_notification_listeners includes $LISTENER: true"
  else
    echo "enabled_notification_listeners includes $LISTENER: false"
  fi
  echo "dumpsys notification lines about $OUR_PKG (no notification content):"
  q dumpsys notification | grep -F "$OUR_PKG" | grep -vE 'android\.(title|text|bigText|subText|infoText|summaryText)' || true
} > "$OUT/listener.txt"
q getprop | grep -E '^\[ro\.build\.' > "$OUT/props.txt" || true

step "DEVICE-VERIFY probes"
{
  echo "## features (activities_on_secondary_displays, freeform)"
  q pm list features | grep -E 'secondary_displays|freeform' || echo "(none)"
  echo "## settings global enable_freeform_support"
  q settings get global enable_freeform_support || true
  echo "## com.waze resizeability and version"
  q dumpsys package com.waze | grep -iE 'resiz|versionName=' | sort -u || true
  echo "## MCU broadcasts (sender uid; expect callerUid=1000)"
  q dumpsys activity broadcasts | awk '/act=com\.unibroad\.mcu/ { print; n = 4; next } n > 0 { n--; if ($0 ~ /caller/) print }' | head -n 40 || true
  echo "## power and screen"
  q dumpsys power | grep -E 'mWakefulness=|Display Power: state=|mScreenBrightnessSetting=|mStayOn=' || true
  echo "## boot animation property (debug.sf.nobootanimation; empty = default)"
  q getprop debug.sf.nobootanimation || true
  echo "## window stack, top first (titles only)"
  q dumpsys window windows | grep -E '^  Window #' | head -n 40 || true
  echo "## STREAM_MUSIC"
  q dumpsys audio | grep -A6 -E '^- STREAM_MUSIC:' | head -n 8 || true
  echo "## log buffer sizes (how far back logcat.txt can reach)"
  q logcat -g || true
  echo "## boot timing properties"
  q getprop | grep -E '^\[(ro\.boottime\.|sys\.boot_completed|dev\.bootcomplete)' || true
  echo "## CLA Home processes and logcat children"
  q ps -A -o PID,PPID,USER,%CPU,RSS,NAME | awk 'NR == 1 || /app\.clahome|logcat/' || true
} > "$OUT/checks.txt"

# ---------------------------------------------------------------------------------------------------------
step "Summary"
crashes="$(awk '/FATAL EXCEPTION/ { pending = 3; next } pending > 0 { pending--; if ($0 ~ /Process: app\.clahome([,]|$)/) { n++; pending = 0 } } END { print n + 0 }' "$OUT/logcat.txt")"
janky="$(sed -n 's/^Janky frames: \(.*\)$/\1/p' "$OUT/gfxinfo.txt" | head -n 1)"
total="$(sed -n 's/^Total frames rendered: \(.*\)$/\1/p' "$OUT/gfxinfo.txt" | head -n 1)"
p90="$(sed -n 's/^90th percentile: \(.*\)$/\1/p' "$OUT/gfxinfo.txt" | head -n 1)"
{
  echo "CLA Home capture summary (${LABEL:-no label}), $(date '+%Y-%m-%d %H:%M:%S')"
  echo "app.version: $(dump_value app.version)"
  echo "app.install: $(dump_value app.install)"
  echo "versions: $(dump_value versions)"
  echo "unit.fingerprint: $(q getprop ro.build.fingerprint || true)"
  echo "unit.uptime: $(q uptime | sed 's/^ *//' || true)"
  echo "process.uptime: $(dump_value uptime.process)"
  echo "crashes.logcat: $crashes FATAL EXCEPTION(s) for $OUR_PKG in the last $MINUTES min"
  echo "crashes.guard: $(dump_value crashGuard.count) (safe mode: $(dump_value crashGuard.safeMode))"
  echo "frames.total: ${total:-?}"
  echo "frames.janky: ${janky:-?}"
  echo "frames.p90: ${p90:-?}"
  echo "can.fps: $(dump_value car.fps) ($(dump_value car.source), last frame $(dump_value car.lastFrameAge) ago)"
  echo "can.0x36: $(dump_value car.frame.0x36)"
  echo "can.frames: $(dump_value car.frames)"
  echo "can.detail: $(dump_value car.detail)"
  echo "speed: $(dump_value speed.source) $(dump_value speed.kmh) km/h, moving $(dump_value speed.moving), lockouts $(dump_value lockouts)"
  echo "relay.state: $(dump_value relay.state)"
  echo "waze: $(dump_value waze.active) (strategy $(dump_value waze.strategy))"
  echo "visualizer: $(dump_value visualizer)"
  echo "stockService: $(dump_value stockService)"
  echo "setupCode: $(dump_value setupCode)"
} > "$OUT/summary.txt"
sed 's/^/    /' "$OUT/summary.txt"

# ---------------------------------------------------------------------------------------------------------
if [[ $SCREENSHOT -eq 1 ]]; then
  step "Screenshot"
  warn "The screen may show caller names and numbers, or the Send-to-CLA setup QR (a secret)."
  # A fresh look right before the capture (the QR could have been revealed since the dump above).
  setup="$(q dumpsys activity service "$SERVICE" --no-frames | sed -n 's/^setupCode: //p' | head -n 1 || true)"
  if [[ "$setup" != "hidden" ]]; then
    warn "Refused: the dump says setupCode='${setup:-unknown}' (screenshots only when it is 'hidden'; leave Settings first)."
  elif [[ $DRY_RUN -eq 1 ]]; then
    info "[dry-run] adb exec-out screencap -p > $OUT/screen.png"
  else
    confirm "No call on screen and nothing private showing? Type 'screen-ok' to capture:" "screen-ok"
    adb exec-out screencap -p > "$OUT/screen.png"
    chmod 600 "$OUT/screen.png" 2>/dev/null || true
    info "screen.png ($(wc -c < "$OUT/screen.png" | tr -d ' ') bytes): local only"
  fi
fi

if [[ $RESET_GFX -eq 1 ]]; then
  step "Resetting CLA Home's frame stats (--reset-gfx)"
  mut "dumpsys gfxinfo $OUR_PKG reset"
  info "The next collect.sh covers only what happens from now"
fi

info "Done: $OUT (local only; the orchestrator reads summary.txt first)"
