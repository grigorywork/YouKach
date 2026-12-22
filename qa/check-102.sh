#!/usr/bin/env bash
# Run with Android SDK 35 and the debug APK targeting the emulator.
set -euo pipefail
cd "$(dirname "$0")/.."
variant="$1"
case "$variant" in
    debug) tasks=(:app:testDebugUnitTest --rerun :app:lintDebug :app:assembleDebug -PemulatorOnly);;
    release) tasks=(:app:testReleaseUnitTest --rerun :app:lintRelease :app:assembleRelease);;
    *) exit 2;;
esac
out=verification/download-cards-1.0.2
mkdir -p "$out"
"${GRADLE_COMMAND:-./gradlew}" "${tasks[@]}" "${@:2}"
PYTHONPATH=qa python3 - "$variant" "$out" <<'PY'
from record_checks import collect
import sys,json
from pathlib import Path
report=collect(sys.argv[1])
print(report)
(Path(sys.argv[2]) / (sys.argv[1]+'-tests.json')).write_text(json.dumps(report,indent=2)+'\n')
PY
if [[ "$variant" == debug ]]; then
    python3 qa/apk_debug.py
    python3 qa/video_sites.py > "$out/dispatch.json"
    python3 qa/engine_check.py > "$out/engine.json"
    python3 qa/quality.py > "$out/quality.json"
    python3 qa/vk_playlist.py > "$out/vk-playlist.json"
    python3 qa/catalog.py > "$out/catalog.json"
    bash qa/measure.sh 10000 45 > "$out/benchmark.json"
fi
