#!/usr/bin/env bash
# Run after the debug Kotlin classes have been built and an isolated emulator is online.
set -euo pipefail
cd "$(dirname "$0")/.."
output="${1:-.gradle/hard-results}"
mkdir -p "$output"
run_case() {
    local label=$1
    shift
    echo "Checking $label" >&2
    "$@" > "$output/$label.tmp"
    python3 -m json.tool "$output/$label.tmp" > /dev/null
    mv "$output/$label.tmp" "$output/$label.json"
}
export PYTHONOPTIMIZE=0
run_case 100k env HEAP=192m MODE=queue bash qa/hard_playlists.sh 100000 129
run_case 1m env HEAP=768m MODE=queue bash qa/hard_playlists.sh 1000000 4097
run_case 1m-512 env HEAP=768m MODE=queue bash qa/hard_playlists.sh 1000000 512
run_case stream-100k env HEAP=192m MODE=stream bash qa/hard_playlists.sh 100000
run_case stream-1m env HEAP=768m MODE=stream bash qa/hard_playlists.sh 1000000
run_case batch python3 qa/hard_batch.py --count 10000
run_case codecs python3 qa/hard_codecs.py
run_case 8k python3 qa/hard_video.py --large
run_case android-db bash qa/hard_android.sh 50000
python3 qa/hard_report.py "$output"
