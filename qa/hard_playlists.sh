#!/usr/bin/env bash
# Requires :app:compileDebugKotlin. AUDIO_FORMAT=m4a or mp3 selects audio. Empty selects video.
set -euo pipefail
cd "$(dirname "$0")/.."
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
out=$(mktemp -d)
trap 'find "$out" -type f -name "*.class" -delete; rmdir "$out"' EXIT
cp="$out:app/build/tmp/kotlin-classes/debug"
for name in kotlin-stdlib-2.1.21 json-20250107 jackson-core-2.18.3 kotlinx-coroutines-core-jvm-1.10.2; do
    cp="$cp:$(find "$cache" -name "$name.jar" -print -quit)"
done
sources=(qa/HardPlaylists.java)
if [[ "${MODE:-queue}" == "stream" ]]; then
    cp="$cp:${ANDROID_HOME:?}/platforms/android-35/android.jar"
    sources+=(qa/HardCatalog.java)
    mode=HardCatalog
elif [[ "${MODE:-queue}" == "queue" ]]; then
    mode=HardPlaylists
else
    echo "Expected MODE=stream or queue" >&2
    exit 2
fi
javac -encoding UTF-8 -cp "$cp" -d "$out" "${sources[@]}"
java "-Xmx${HEAP:-768m}" -XX:ActiveProcessorCount=2 -cp "$cp" "$mode" "${1:-100000}" "${2:-129}"
