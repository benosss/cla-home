#!/usr/bin/env bash
# Runs Gradle for THIS checkout while holding a machine-wide lock, so parallel worktree agents
# take turns (the build machine has 8 GB RAM). Usage: scripts/gradle-locked.sh <gradle args...>
# Safe to Ctrl-C / kill: the lock is released on exit, and a lock whose owner died is reclaimed.
set -u
LOCK=/tmp/cla-home-gradle.lock
export JAVA_HOME="${JAVA_HOME:-/Library/Java/JavaVirtualMachines/jdk-20.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
waited=0
while ! mkdir "$LOCK" 2>/dev/null; do
  owner="$(cat "$LOCK/pid" 2>/dev/null || true)"
  if [ -n "$owner" ] && ! kill -0 "$owner" 2>/dev/null; then
    rm -rf "$LOCK"; continue                      # owner died: reclaim
  fi
  sleep 3; waited=$((waited + 3))
done
echo $$ > "$LOCK/pid"
trap 'rm -rf "$LOCK"' EXIT INT TERM
echo "[gradle-locked] lock acquired after ${waited}s for $ROOT"
cd "$ROOT" && ./gradlew "$@"
