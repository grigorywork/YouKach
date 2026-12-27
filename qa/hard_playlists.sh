#!/usr/bin/env bash
# Requires :app:compileDebugKotlin. Use a separate output directory from the timed audit.
set -euo pipefail
cd "$(dirname "$0")/.."
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
out=.gradle/hard-playlists
mkdir -p "$out"
cp="$out:app/build/tmp/kotlin-classes/debug"
for name in kotlin-stdlib-2.1.21 json-20250107 jackson-core-2.18.3 kotlinx-coroutines-core-jvm-1.10.2; do
    cp="$cp:$(find "$cache" -name "$name.jar" -print -quit)"
done
if [[ "${MODE:-queue}" == "stream" ]]; then
    cp="$cp:${ANDROID_HOME:?}/platforms/android-35/android.jar"
    mode=HardCatalog
else
    mode=HardPlaylists
fi
javac -encoding UTF-8 -cp "$cp" -d "$out" "qa/$mode.java"
java "-Xmx${HEAP:-768m}" -XX:ActiveProcessorCount=2 -cp "$cp" "$mode" "${1:-100000}" "${2:-129}"
