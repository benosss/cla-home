#!/bin/zsh
# Re-enable every app disabled during the 2026-11-20 clean-up
export ANDROID_SERIAL=${ANDROID_SERIAL:-192.168.100.15:5678}
for p in $(cat "$(dirname $0)/disabled-apps.txt"); do adb shell pm enable $p; done
