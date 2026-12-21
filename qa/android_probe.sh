#!/usr/bin/env bash
# Run only against the designated test device. Set ANDROID_SERIAL when several are attached.
set -euo pipefail
cd "$(dirname "$0")/.."
stage="${1:-stage1}"
case "$stage" in
    stage[1-6]|audit|optimization) ;;
    *) exit 2 ;;
esac
out="verification/audit-1.0.1/$stage"
mkdir -p "$out"
instrument="ru.youkach.app.debug/ru.youkach.app.EngineProbe"
adb shell pm list instrumentation | grep -F "$instrument" > /dev/null
adb shell am instrument -w "$instrument" | tee "$out/probe.log"
grep -q '^INSTRUMENTATION_RESULT: check=PASS' "$out/probe.log"
grep -q '^INSTRUMENTATION_CODE: -1' "$out/probe.log"
