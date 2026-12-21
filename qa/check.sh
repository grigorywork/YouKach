#!/usr/bin/env bash
# Usage: qa/check.sh stage1 [-PemulatorOnly] [--offline]
set -euo pipefail
cd "$(dirname "$0")/.."
stage="${1:?Use a stage name, such as stage1}"
shift
if [[ ! "$stage" =~ ^(stage[1-6]|audit|optimization)$ ]]; then
    echo 'Unexpected stage name' >&2
    exit 2
fi
launcher="${GRADLE_COMMAND:-./gradlew}"
"$launcher" :app:testDebugUnitTest :app:assembleDebug :app:lintDebug "$@"
python3 qa/record_checks.py "$stage"
python3 qa/apk_debug.py
if [[ "$stage" == stage1 || "$stage" == stage6 ]]; then
    python3 qa/engine_check.py > "verification/audit-1.0.1/$stage/engine.json"
fi
if [[ "$stage" == stage3 || "$stage" == stage6 ]]; then
    python3 qa/quality.py > "verification/audit-1.0.1/$stage/quality.json"
fi
if [[ "$stage" == stage5 || "$stage" == stage6 ]]; then
    python3 qa/catalog.py > "verification/audit-1.0.1/$stage/catalog.json"
fi
